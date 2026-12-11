#!/usr/bin/env python3
"""Writes the one-node ONNX graph through which ONNX Runtime's QNN provider loads a context
binary made by Qualcomm's tools: an EPContext node that names the binary file beside it, with
the inputs and the output of the exported encoder (the same shape as ONNX Runtime's own
gen_qnn_ctx_onnx_model.py gives).

usage: make-wrapper.py <exported encoder.onnx> <out.onnx> <binary file name beside it> <graph name>
"""
import sys

from onnx import TensorProto, helper, load, save

exported, out, binary, graph_name = sys.argv[1:5]
x = next(i for i in load(exported, load_external_data=False).graph.input if i.name == "x")
bands, columns = (d.dim_value for d in x.type.tensor_type.shape.dim[1:3])
# The encoder halves the columns three times, each time rounding up.
frames = columns
for _ in range(3):
    frames = (frames - 1) // 2 + 1
node = helper.make_node(
    "EPContext", name=graph_name, inputs=["x", "length"], outputs=["encoder_out"],
    ep_cache_context=binary, embed_mode=0, source="Qnn", domain="com.microsoft",
)
graph = helper.make_graph(
    [node], graph_name,
    [helper.make_tensor_value_info("x", TensorProto.FLOAT, [1, bands, columns]),
     helper.make_tensor_value_info("length", TensorProto.FLOAT, [1])],
    [helper.make_tensor_value_info("encoder_out", TensorProto.FLOAT, [1, 1024, frames])],
)
model = helper.make_model(graph, producer_name="MS", opset_imports=[helper.make_opsetid("", 13), helper.make_opsetid("com.microsoft", 1)])
model.ir_version = 10  # ONNX Runtime 1.29, on the phone, refuses version 14
save(model, out)
print("written", out, "|", columns, "mel columns,", frames, "frames")
