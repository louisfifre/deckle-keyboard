#!/bin/bash
# Compiles the exported encoder for the AI chip of a Snapdragon 8 Gen 3 (SM8650, Hexagon v75),
# on this computer, with Qualcomm's tools: the converter turns the ONNX graph into a QNN model
# in 16-bit floats, keeping the inputs and the output as the export has them (--preserve_io),
# the generator builds it as a library, and the chip's own compiler, which runs here too, makes
# of it the file the phone loads: a context binary. Beside it goes the one-node graph through
# which ONNX Runtime loads it. The two files of <out dir>/sm8650 go in the app's model folder.
#
# usage: compile-for-chip.sh <dir of the exported encoder.onnx> <out dir>
QAIRT=${QAIRT:-/opt/qairt/qairt/2.40.0.251030}
here=$(dirname "$(readlink -f "$0")")
exported=$(readlink -f "$1")/encoder.onnx
mkdir -p "$2/sm8650" && cd "$2" || exit 1
. /root/qnnenv/bin/activate
. "$QAIRT/bin/envsetup.sh" > /dev/null
set -e

qnn-onnx-converter --input_network "$exported" --output_path encoder.cpp --float_bitwidth 16 --preserve_io > convert.log 2>&1
qnn-model-lib-generator -c encoder.cpp -b encoder.bin -o model_libs -t x86_64-linux-clang > model-lib.log 2>&1

# The chip: SM8650 is soc_id 57. The graph is named after the converter's output file.
cat > htp_config.json <<EOF
{
    "graphs": [ { "vtcm_mb": 8, "O": 3, "graph_names": ["encoder"] } ],
    "devices": [ {
        "device_id": 0, "soc_id": 57, "dsp_arch": "v75",
        "cores": [ { "core_id": 0, "perf_profile": "burst", "rpc_control_latency": 200 } ]
    } ]
}
EOF
cat > htp_backend_extensions.json <<EOF
{
    "backend_extensions": {
        "shared_library_path": "$QAIRT/lib/x86_64-linux-clang/libQnnHtpNetRunExtensions.so",
        "config_file_path": "$PWD/htp_config.json"
    }
}
EOF
qnn-context-binary-generator --backend "$QAIRT/lib/x86_64-linux-clang/libQnnHtp.so" \
  --model ./model_libs/x86_64-linux-clang/libencoder.so --output_dir ./sm8650 --binary_file encoder \
  --config_file htp_backend_extensions.json --log_level info > context-binary.log 2>&1

python "$here/make-wrapper.py" "$exported" sm8650/encoder.onnx encoder.bin encoder
ls -l sm8650
