#!/bin/sh
# ONNX Runtime for iOS into build/: the framework of Microsoft's NuGet package, the Android app's version.
set -e
cd "$(dirname "$0")"
version=1.32.0
sum=a9150bc2992cbbb6722070da9910e1ffa989a8bfc67bdd5bb8e745ca755641db
[ -d build/onnxruntime.xcframework ] && exit 0
mkdir -p build/onnxruntime
curl -sfL -o build/onnxruntime/ort.zip "https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/$version/microsoft.ml.onnxruntime.$version.nupkg"
echo "$sum  build/onnxruntime/ort.zip" | shasum -a 256 -c -
unzip -qo build/onnxruntime/ort.zip runtimes/ios/native/onnxruntime.xcframework.zip -d build/onnxruntime
unzip -qo build/onnxruntime/runtimes/ios/native/onnxruntime.xcframework.zip -d build
rm -r build/onnxruntime
