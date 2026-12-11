#!/bin/bash
QAIRT=${QAIRT:-/opt/qairt/qairt/2.40.0.251030}
here=$(dirname "$(readlink -f "$0")")
exported=$(readlink -f "$1")/encoder.onnx
mkdir -p "$2/sm8650" && cd "$2" || exit 1
. /root/qnnenv/bin/activate
. "$QAIRT/bin/envsetup.sh" > /dev/null
set -e

qnn-onnx-converter --input_network "$exported" --output_path encoder.cpp --float_bitwidth 16 --preserve_io > convert.log 2>&1
qnn-model-lib-generator -c encoder.cpp -b encoder.bin -o model_libs -t x86_64-linux-clang > model-lib.log 2>&1

# SM8650 is soc_id 57 for Qualcomm's tools; the graph is named after the converter's output file.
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
