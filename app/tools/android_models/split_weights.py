"""The htdemucs ONNX without its weights, for the Android app (docs/ANDROID.md).

The weights' license is unclear (the author's README), so the project does not redistribute them: the app fetches
the author's own file from Hugging Face (adefossez/HTDemucs, 955717e8.safetensors, float16) and builds the
network's constants from it. This script writes, next to each other:

- htdemucs_graph.onnx: the network from export_htdemucs.py with every float constant marked as external data and
  no data written, so the file holds the structure only;
- htdemucs_weights.json: for each such constant, its recipe from the safetensors file: the tensor `key`, optionally
  `rows` [a, b) of its first axis, `transpose` (2-D), `scale`, then the constant's `shape`.

It checks itself: every constant built by the recipes must equal the exported one exactly, and ONNX Runtime fed the
built constants must give the same output as the exported model.

    .venv\\Scripts\\python.exe tools\\android_models\\split_weights.py <htdemucs_core.onnx> <out dir>
"""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

import numpy as np

REPOSITORY, REVISION, FILE = "adefossez/HTDemucs", "cbc8a9b1a87023b7fd74e7b3412e6321c0eab003", "955717e8.safetensors"


def build(weights: dict[str, np.ndarray], recipe: dict) -> np.ndarray:
    """One constant from the float32 weights, as the app's Kotlin builds it."""
    a = weights[recipe["key"]]
    if "rows" in recipe:
        a = a[recipe["rows"][0]:recipe["rows"][1]]
    if recipe.get("transpose"):
        a = a.T
    if "scale" in recipe:
        a = a * np.float32(recipe["scale"])
    return np.ascontiguousarray(a, dtype=np.float32).reshape(recipe["shape"])


def recipes(weights: dict[str, np.ndarray], constants: dict[str, np.ndarray]) -> dict[str, dict]:
    """The recipe of each float constant: a copy, a transpose, a slice of q/k/v (transposed or not), or the
    frequency embedding times its scale; found by comparing the values exactly."""
    def digest(a):
        return hashlib.sha1(np.ascontiguousarray(a, dtype=np.float32).tobytes()).hexdigest()

    known: dict[str, dict] = {}
    for key, value in weights.items():
        variants = [({}, value)]
        if value.ndim == 2:
            variants.append(({"transpose": True}, value.T))
        if value.ndim in (1, 2) and value.shape[0] % 3 == 0:  # in_proj: q, k and v stacked on the first axis
            third = value.shape[0] // 3
            for block in range(3):
                rows = [block * third, (block + 1) * third]
                part = value[rows[0]:rows[1]]
                variants.append(({"rows": rows}, part))
                if part.ndim == 2:
                    variants.append(({"rows": rows, "transpose": True}, part.T))
        if key == "freq_emb.embedding.weight":  # ScaledEmbedding: weight × scale, used transposed
            variants.append(({"transpose": True, "scale": 10.0}, value.T * np.float32(10.0)))
        for extra, variant in variants:
            known.setdefault(digest(variant), {"key": key, **extra})
    found = {}
    for name, value in constants.items():
        recipe = known.get(digest(value))
        if recipe is None:
            raise SystemExit(f"no recipe for {name} {value.shape}")
        found[name] = {**recipe, "shape": list(value.shape)}
    return found


def main(model_path: Path, out: Path) -> None:
    import onnx
    import onnxruntime as ort
    from huggingface_hub import hf_hub_download
    from onnx import numpy_helper
    from safetensors.numpy import load_file

    weights = {k: v.astype(np.float32) for k, v in load_file(hf_hub_download(REPOSITORY, FILE, revision=REVISION)).items()}
    model = onnx.load(str(model_path))
    constants = {i.name: numpy_helper.to_array(i) for i in model.graph.initializer if i.data_type == onnx.TensorProto.FLOAT}
    found = recipes(weights, constants)
    built = {name: build(weights, recipe) for name, recipe in found.items()}
    assert all(np.array_equal(built[n], constants[n]) for n in found), "a recipe does not rebuild its constant"

    for initializer in model.graph.initializer:
        if initializer.name in found:  # external, with no data written: the app supplies it
            initializer.ClearField("raw_data")
            initializer.ClearField("float_data")
            initializer.data_location = onnx.TensorProto.EXTERNAL
            del initializer.external_data[:]
            for k, v in (("location", "htdemucs.safetensors"), ("offset", "0"), ("length", "0")):
                initializer.external_data.add(key=k, value=v)
    out.mkdir(parents=True, exist_ok=True)
    graph = out / "htdemucs_graph.onnx"
    graph.write_bytes(model.SerializeToString())
    (out / "htdemucs_weights.json").write_text(json.dumps(
        {"repository": REPOSITORY, "revision": REVISION, "file": FILE, "constants": found}, indent=0) + "\n", encoding="utf-8")

    reference = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
    options = ort.SessionOptions()
    options.add_external_initializers(list(built), [ort.OrtValue.ortvalue_from_numpy(built[n]) for n in built])
    split = ort.InferenceSession(str(graph), options, providers=["CPUExecutionProvider"])
    feeds = {i.name: np.random.default_rng(0).standard_normal([d if isinstance(d, int) else 1 for d in i.shape]).astype(np.float32)
             for i in reference.get_inputs()}
    for a, b in zip(reference.run(None, feeds), split.run(None, feeds)):
        assert np.array_equal(a, b), f"outputs differ by {np.abs(a - b).max()}"
    sys.stdout.write(f"{graph}: {graph.stat().st_size} bytes, {len(found)} constants from {FILE}; outputs identical\n")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
