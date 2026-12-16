"""Audio Stems: split your own audio files (or a song found on YouTube) into stems to practise with."""

import os

# ONNX Runtime's builds send usage events to Microsoft by default; here and in every process started from here they do not.
os.environ["ORT_DISABLE_TELEMETRY"] = "1"
# The model downloads tell Hugging Face no more than any download does (its library adds the PyTorch version otherwise).
os.environ["HF_HUB_DISABLE_TELEMETRY"] = "1"
