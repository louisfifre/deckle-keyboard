#!/bin/bash
# Sets up, in Ubuntu 22.04, what the recipe of the encoder compiled ahead needs: Qualcomm's SDK
# (QAIRT 2.40) unpacked under /opt/qairt, a Python environment with NeMo for the export, and
# another with what Qualcomm's converter asks for. Run as root, once.
#
# usage: setup.sh <QAIRT zip, v2.40.0.251030>
set -e
QAIRT=/opt/qairt/qairt/2.40.0.251030
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q python3-venv python3-pip python3-dev unzip build-essential clang libc++-dev libc++abi-dev libsndfile1 ffmpeg

mkdir -p /opt/qairt
unzip -q -o "$1" -d /opt/qairt

# The export: NeMo on a processor-only PyTorch.
[ -x /root/py310/bin/python ] || python3 -m venv /root/py310
/root/py310/bin/pip install -q --upgrade pip wheel
/root/py310/bin/pip install -q torch torchaudio --index-url https://download.pytorch.org/whl/cpu
/root/py310/bin/pip install -q "nemo_toolkit[asr]" onnx onnxruntime onnxscript

# The conversion: the packages Qualcomm's own check installs, then the ONNX version its
# converter reads. onnx 1.16.1 needs protobuf 3.20, and pip would take a newer one.
[ -x /root/qnnenv/bin/python ] || python3 -m venv /root/qnnenv
. /root/qnnenv/bin/activate
python "$QAIRT/bin/check-python-dependency"
pip install -q onnx==1.16.1 onnxsim protobuf==3.20.3
echo "set up: $QAIRT, /root/py310, /root/qnnenv"
