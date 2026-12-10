//! The encoder as the AI chip needs it.
//!
//! Qualcomm's AI chip (HTP) computes an FP16 graph in FP16, whose largest value is 65 504. The
//! encoder's layer normalizations take frames whose variance reaches 2.6·10⁵ in its first layer,
//! and whose sum of squares passes 65 504 in all of them (measured on the processor, on speech):
//! computed in FP16, the variance overflows and the normalized frame is lost. A normalization
//! gives the same result when its input is divided by a number and its epsilon by that number
//! squared, so each one is given its input divided by 256 and its epsilon by 256². By a power of
//! two the division is exact, and the processor's output does not change.
//!
//! The file is an ONNX model, a protocol buffer: the rewrite walks its fields, changes only the
//! normalization nodes, adds one constant, and copies everything else as it is, the weights
//! included, without holding them in memory.

use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::Path;

/// Each normalization's input is multiplied by 2^-SCALE_EXPONENT.
const SCALE_EXPONENT: u32 = 8;
/// The name of the constant the inputs are multiplied by.
const SCALE_NAME: &str = "chip_layer_norm_scale";

// Field numbers of the ONNX schema (onnx.proto) that the rewrite reads or writes.
const MODEL_GRAPH: u64 = 7;
const GRAPH_NODE: u64 = 1;
const GRAPH_INITIALIZER: u64 = 5;
const NODE_INPUT: u64 = 1;
const NODE_OUTPUT: u64 = 2;
const NODE_NAME: u64 = 3;
const NODE_OP_TYPE: u64 = 4;
const NODE_ATTRIBUTE: u64 = 5;
const ATTRIBUTE_NAME: u64 = 1;
const ATTRIBUTE_FLOAT: u64 = 2;
const ATTRIBUTE_TYPE: u64 = 20;
const ATTRIBUTE_TYPE_FLOAT: u64 = 1;
const TENSOR_DATA_TYPE: u64 = 2;
const TENSOR_NAME: u64 = 8;
const TENSOR_RAW_DATA: u64 = 9;
const TENSOR_FLOAT16: u64 = 10;
/// ONNX's default epsilon of a normalization that names none.
const DEFAULT_EPSILON: f32 = 1e-5;

// Protocol buffer wire types.
const VARINT: u64 = 0;
const FIXED64: u64 = 1;
const LENGTH: u64 = 2;
const FIXED32: u64 = 5;

/// Writes to `to` the FP16 model of `from` with every layer normalization's input divided by 256
/// and its epsilon by 256²; answers how many normalizations were changed.
pub fn scale_layer_norms(from: &Path, to: &Path) -> io::Result<usize> {
    let mut input = BufReader::new(File::open(from)?);
    let end = input.get_ref().metadata()?.len();
    // What the new file is made of, in order: bytes written here, or a stretch of the old file.
    let mut pieces = Vec::new();
    let mut scaled = 0;
    while input.stream_position()? < end {
        let start = input.stream_position()?;
        let (field, wire) = split_key(read_varint(&mut input)?);
        if field == MODEL_GRAPH && wire == LENGTH {
            let length = read_varint(&mut input)?;
            let graph_start = input.stream_position()?;
            let mut graph = Vec::new();
            let mut size = 0u64;
            while input.stream_position()? < graph_start + length {
                let entry_start = input.stream_position()?;
                let (entry, entry_wire) = split_key(read_varint(&mut input)?);
                if entry == GRAPH_NODE && entry_wire == LENGTH {
                    let mut node = vec![0; read_varint(&mut input)? as usize];
                    input.read_exact(&mut node)?;
                    if let Some(nodes) = scale_node(&node) {
                        scaled += 1;
                        size += nodes.len() as u64;
                        graph.push(Piece::Bytes(nodes));
                        continue;
                    }
                } else {
                    skip(&mut input, entry_wire)?;
                }
                let stretch = input.stream_position()? - entry_start;
                size += stretch;
                graph.push(Piece::Copy(entry_start, stretch));
            }
            let constant = field_bytes(GRAPH_INITIALIZER, &scale_constant());
            size += constant.len() as u64;
            graph.push(Piece::Bytes(constant));
            let mut header = key(MODEL_GRAPH, LENGTH);
            header.extend(varint(size));
            pieces.push(Piece::Bytes(header));
            pieces.extend(graph);
        } else {
            skip(&mut input, wire)?;
            pieces.push(Piece::Copy(start, input.stream_position()? - start));
        }
    }

    let mut output = BufWriter::new(File::create(to)?);
    for piece in pieces {
        match piece {
            Piece::Bytes(bytes) => output.write_all(&bytes)?,
            Piece::Copy(at, length) => {
                input.seek(SeekFrom::Start(at))?;
                let copied = io::copy(&mut (&mut input).take(length), &mut output)?;
                if copied != length {
                    return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "model shorter than its fields"));
                }
            }
        }
    }
    output.flush()?;
    Ok(scaled)
}

enum Piece {
    Bytes(Vec<u8>),
    /// Where in the old file, and how many bytes.
    Copy(u64, u64),
}

/// For a layer normalization node, the two graph entries that replace it: a multiplication of
/// its input by the scale, then the node itself, reading the scaled input and with its epsilon
/// divided. None for any other node.
fn scale_node(node: &[u8]) -> Option<Vec<u8>> {
    let fields = fields(node)?;
    let text = |number| fields.iter().find(|f| f.number == number).map(|f| f.payload);
    if text(NODE_OP_TYPE)? != b"LayerNormalization" {
        return None;
    }
    let input = text(NODE_INPUT)?;
    let mut scaled_input = text(NODE_OUTPUT)?.to_vec();
    scaled_input.extend_from_slice(b"_input_scaled");

    let mut multiply = Vec::new();
    multiply.extend(field_bytes(NODE_INPUT, input));
    multiply.extend(field_bytes(NODE_INPUT, SCALE_NAME.as_bytes()));
    multiply.extend(field_bytes(NODE_OUTPUT, &scaled_input));
    multiply.extend(field_bytes(NODE_NAME, &scaled_input));
    multiply.extend(field_bytes(NODE_OP_TYPE, b"Mul"));

    let divided = |epsilon: f32| epsilon / (1u32 << (2 * SCALE_EXPONENT)) as f32;
    let mut norm = Vec::new();
    let (mut first_input, mut has_epsilon) = (true, false);
    for f in &fields {
        if f.number == NODE_INPUT && first_input {
            first_input = false;
            norm.extend(field_bytes(NODE_INPUT, &scaled_input));
        } else if f.number == NODE_ATTRIBUTE && attribute_name(f.payload) == Some(&b"epsilon"[..]) {
            has_epsilon = true;
            let epsilon = attribute_float(f.payload).unwrap_or(DEFAULT_EPSILON);
            norm.extend(field_bytes(NODE_ATTRIBUTE, &float_attribute("epsilon", divided(epsilon))));
        } else {
            norm.extend_from_slice(f.whole);
        }
    }
    if !has_epsilon {
        norm.extend(field_bytes(NODE_ATTRIBUTE, &float_attribute("epsilon", divided(DEFAULT_EPSILON))));
    }

    let mut entries = field_bytes(GRAPH_NODE, &multiply);
    entries.extend(field_bytes(GRAPH_NODE, &norm));
    Some(entries)
}

/// The scale as an FP16 scalar constant: 2^-SCALE_EXPONENT.
fn scale_constant() -> Vec<u8> {
    let half: u16 = ((15 - SCALE_EXPONENT) as u16) << 10;
    let mut tensor = key(TENSOR_DATA_TYPE, VARINT);
    tensor.extend(varint(TENSOR_FLOAT16));
    tensor.extend(field_bytes(TENSOR_NAME, SCALE_NAME.as_bytes()));
    tensor.extend(field_bytes(TENSOR_RAW_DATA, &half.to_le_bytes()));
    tensor
}

fn float_attribute(name: &str, value: f32) -> Vec<u8> {
    let mut attribute = field_bytes(ATTRIBUTE_NAME, name.as_bytes());
    attribute.extend(key(ATTRIBUTE_FLOAT, FIXED32));
    attribute.extend(value.to_le_bytes());
    attribute.extend(key(ATTRIBUTE_TYPE, VARINT));
    attribute.extend(varint(ATTRIBUTE_TYPE_FLOAT));
    attribute
}

fn attribute_name(attribute: &[u8]) -> Option<&[u8]> {
    fields(attribute)?.into_iter().find(|f| f.number == ATTRIBUTE_NAME).map(|f| f.payload)
}

fn attribute_float(attribute: &[u8]) -> Option<f32> {
    let f = fields(attribute)?.into_iter().find(|f| f.number == ATTRIBUTE_FLOAT)?;
    Some(f32::from_le_bytes(f.payload.try_into().ok()?))
}

/// One field of a message held in memory: its number, its payload (the bytes of a length-delimited
/// or fixed field, the varint's bytes otherwise), and the whole field as written.
struct Field<'a> {
    number: u64,
    payload: &'a [u8],
    whole: &'a [u8],
}

fn fields(message: &[u8]) -> Option<Vec<Field<'_>>> {
    let mut out = Vec::new();
    let mut at = 0;
    while at < message.len() {
        let start = at;
        let (number, wire) = split_key(varint_at(message, &mut at)?);
        let payload_start;
        match wire {
            VARINT => {
                payload_start = at;
                varint_at(message, &mut at)?;
            }
            FIXED64 | FIXED32 => {
                payload_start = at;
                at += if wire == FIXED64 { 8 } else { 4 };
            }
            LENGTH => {
                let length = varint_at(message, &mut at)? as usize;
                payload_start = at;
                at += length;
            }
            _ => return None,
        }
        if at > message.len() {
            return None;
        }
        out.push(Field { number, payload: &message[payload_start..at], whole: &message[start..at] });
    }
    Some(out)
}

fn varint_at(bytes: &[u8], at: &mut usize) -> Option<u64> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let byte = *bytes.get(*at)?;
        *at += 1;
        value |= u64::from(byte & 0x7f) << shift;
        if byte < 0x80 {
            return Some(value);
        }
    }
    None
}

fn read_varint(input: &mut impl Read) -> io::Result<u64> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let mut byte = [0u8];
        input.read_exact(&mut byte)?;
        value |= u64::from(byte[0] & 0x7f) << shift;
        if byte[0] < 0x80 {
            return Ok(value);
        }
    }
    Err(io::Error::new(io::ErrorKind::InvalidData, "varint too long"))
}

/// Moves past the payload of a field whose key was just read.
fn skip(input: &mut BufReader<File>, wire: u64) -> io::Result<()> {
    let length = match wire {
        VARINT => return read_varint(input).map(drop),
        FIXED64 => 8,
        FIXED32 => 4,
        LENGTH => read_varint(input)? as i64,
        _ => return Err(io::Error::new(io::ErrorKind::InvalidData, format!("unknown wire type {wire}"))),
    };
    input.seek_relative(length)
}

fn split_key(key: u64) -> (u64, u64) {
    (key >> 3, key & 7)
}

fn key(number: u64, wire: u64) -> Vec<u8> {
    varint(number << 3 | wire)
}

fn varint(mut value: u64) -> Vec<u8> {
    let mut out = Vec::new();
    loop {
        let byte = (value & 0x7f) as u8;
        value >>= 7;
        if value == 0 {
            out.push(byte);
            return out;
        }
        out.push(byte | 0x80);
    }
}

fn field_bytes(number: u64, payload: &[u8]) -> Vec<u8> {
    let mut out = key(number, LENGTH);
    out.extend(varint(payload.len() as u64));
    out.extend_from_slice(payload);
    out
}
