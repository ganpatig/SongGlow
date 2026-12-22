"""
Writes a trained network as the file the app uses, and checks that it still gives the same answers.

    python export.py <network.pt> <songnet.tflite>
"""
import sys
import time

import numpy as np
import torch

from network import BANDS, Net

PAIRS = 113  # twelve seconds, as SoundLook.kt fills it


class ForPhone(torch.nn.Module):
    """Takes what SoundLook.picture writes and gives what SongSearch reads: how likely each value is, against how common it is."""

    def __init__(self, net, common):
        super().__init__()
        self.net = net
        self.register_buffer("common", common.log().reshape(1, 1, 32 // 2, 4))

    def forward(self, x):  # [1, pairs, bands, 5]
        y = self.net.pairs(x.permute(0, 3, 1, 2)).permute(0, 2, 1).reshape(1, 2 * PAIRS, 16, 4)
        return (torch.log_softmax(y, 3) - self.common).reshape(1, PAIRS, 128)


def fused(module):
    """Lets every convolution do the scaling that follows it as well."""
    for name, child in module.named_children():
        if isinstance(child, torch.nn.Sequential) and len(child) >= 2 and isinstance(child[0], torch.nn.Conv2d) and isinstance(child[1], torch.nn.BatchNorm2d):
            child[0] = torch.nn.utils.fusion.fuse_conv_bn_eval(child[0], child[1])
            child[1] = torch.nn.Identity()
        fused(child)
    return module


def main():
    import litert_torch
    saved = torch.load(sys.argv[1], map_location="cpu")
    net = Net()
    net.load_state_dict(saved["net"])
    plain = ForPhone(net, saved["prior"]).eval()
    phone = ForPhone(fused(net), saved["prior"]).eval()
    torch.manual_seed(1)
    x = torch.randn(1, PAIRS, BANDS, 5)
    x[..., 4] = 1
    x[:, 60:] = 0  # the rest of a shorter recording
    with torch.no_grad():
        want = plain(x).numpy()
        print("fused, largest difference: %.6f" % np.abs(phone(x).numpy() - want).max())
    # Fused weights belong to the graph as they are, and nothing is trained any more.
    for p in phone.parameters():
        p.requires_grad_(False)
    made = litert_torch.convert(phone, (x,))
    made.export(sys.argv[2])

    from ai_edge_litert.interpreter import Interpreter
    run = Interpreter(sys.argv[2], num_threads=2)
    run.allocate_tensors()
    i, o = run.get_input_details()[0], run.get_output_details()[0]
    print("takes", i["shape"], i["dtype"].__name__, "gives", o["shape"], o["dtype"].__name__)
    run.set_tensor(i["index"], x.numpy())
    run.invoke()
    got = run.get_tensor(o["index"])
    worst = np.abs(got - want).max()
    start = time.time()
    for _ in range(20):
        run.invoke()
    print("largest difference: %.6f, one run takes %.0f ms here" % (worst, 1000 * (time.time() - start) / 20))
    ops = {}
    for d in run._get_ops_details():
        ops[d["op_name"]] = ops.get(d["op_name"], 0) + 1
    print(ops)
    assert list(i["shape"]) == [1, PAIRS, BANDS, 5] and list(o["shape"]) == [1, PAIRS, 128] and worst < 0.01


if __name__ == "__main__":
    main()
