#!/bin/bash
set -e
QAIRT=/opt/qairt/qairt/2.40.0.251030
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q python3-venv python3-pip python3-dev unzip build-essential clang libc++-dev libc++abi-dev libsndfile1 ffmpeg

mkdir -p /opt/qairt
unzip -q -o "$1" -d /opt/qairt

[ -x /root/py310/bin/python ] || python3 -m venv /root/py310
/root/py310/bin/pip install -q --upgrade pip wheel
/root/py310/bin/pip install -q torch torchaudio --index-url https://download.pytorch.org/whl/cpu
/root/py310/bin/pip install -q "nemo_toolkit[asr]" onnx onnxruntime onnxscript

[ -x /root/qnnenv/bin/python ] || python3 -m venv /root/qnnenv
. /root/qnnenv/bin/activate
python "$QAIRT/bin/check-python-dependency"
# onnx 1.16.1, the version Qualcomm's converter reads, needs protobuf 3.20, and pip would take a newer one.
pip install -q onnx==1.16.1 onnxsim protobuf==3.20.3
echo "set up: $QAIRT, /root/py310, /root/qnnenv"
