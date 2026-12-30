from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).parent))
from export_yoloe_ncnn import inspect_ncnn_param


class NcnnParamInspectionTests(unittest.TestCase):
    def write_param(self, root: Path, body: str) -> Path:
        path = root / "model.ncnn.param"
        path.write_text(body, encoding="utf-8")
        return path

    def test_detects_single_input_and_terminal_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.write_param(Path(tmp), "7767517\n2 2\nInput input 0 1 in0\nConvolution conv 1 1 in0 out0 0=1\n")
            self.assertEqual(
                {"input_name": "in0", "output_name": "out0", "layer_count": 2},
                inspect_ncnn_param(path),
            )

    def test_rejects_unexpected_multiple_outputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.write_param(Path(tmp), "7767517\n3 3\nInput input 0 1 in0\nSplit split 1 2 in0 a b\nReLU relu 1 1 a out0\n")
            with self.assertRaisesRegex(ValueError, "terminal NCNN output"):
                inspect_ncnn_param(path)

    def test_rejects_truncated_layer_records(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.write_param(Path(tmp), "7767517\n1 1\nInput input 0 1\n")
            with self.assertRaises(ValueError):
                inspect_ncnn_param(path)


if __name__ == "__main__":
    unittest.main()
