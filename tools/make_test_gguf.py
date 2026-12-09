#!/usr/bin/env python3
"""Builds a tiny random-weight Qwen3-architecture GGUF for native bridge tests.

The weights are random, so the text is gibberish – but tokenizer, chat template tokens, context
handling, grammar-constrained sampling and cancellation all run through the real llama.cpp code path.
Usage: make_test_gguf.py <llama.cpp checkout> <out.gguf>
"""
import sys
from pathlib import Path

import numpy as np

llama_dir, out = Path(sys.argv[1]), sys.argv[2]
sys.path.insert(0, str(llama_dir / "gguf-py"))
import gguf  # noqa: E402

vocab = gguf.GGUFReader(str(llama_dir / "models" / "ggml-vocab-qwen2.gguf"))
w = gguf.GGUFWriter(out, "qwen3")
n_embd, n_head, n_kv, hd, n_ff, n_layer = 64, 4, 2, 16, 128, 2
w.add_name("spillway-test-qwen3-tiny")
w.add_context_length(4096)
w.add_embedding_length(n_embd)
w.add_block_count(n_layer)
w.add_feed_forward_length(n_ff)
w.add_head_count(n_head)
w.add_head_count_kv(n_kv)
w.add_key_length(hd)
w.add_value_length(hd)
w.add_rope_freq_base(1_000_000.0)
w.add_layer_norm_rms_eps(1e-6)
w.add_file_type(gguf.LlamaFileType.MOSTLY_F16)

n_vocab = 0
for name, field in vocab.fields.items():
    if not name.startswith("tokenizer."):
        continue
    vt = field.types[0]
    val = field.contents()
    if vt == gguf.GGUFValueType.ARRAY:
        sub = field.types[-1]
        w.add_key_value(name, val, vt, sub_type=sub)
        if name == "tokenizer.ggml.tokens":
            n_vocab = len(val)
    else:
        w.add_key_value(name, val, vt)

rng = np.random.default_rng(7)
def t(name, *shape, dtype=np.float16, scale=0.02):
    w.add_tensor(name, (rng.standard_normal(shape) * scale).astype(dtype))
def ones(name, n):
    w.add_tensor(name, np.ones(n, dtype=np.float32))

t("token_embd.weight", n_vocab, n_embd)
for i in range(n_layer):
    p = f"blk.{i}."
    ones(p + "attn_norm.weight", n_embd)
    t(p + "attn_q.weight", n_head * hd, n_embd)
    t(p + "attn_k.weight", n_kv * hd, n_embd)
    t(p + "attn_v.weight", n_kv * hd, n_embd)
    t(p + "attn_output.weight", n_embd, n_head * hd)
    ones(p + "attn_q_norm.weight", hd)
    ones(p + "attn_k_norm.weight", hd)
    ones(p + "ffn_norm.weight", n_embd)
    t(p + "ffn_gate.weight", n_ff, n_embd)
    t(p + "ffn_up.weight", n_ff, n_embd)
    t(p + "ffn_down.weight", n_embd, n_ff)
ones("output_norm.weight", n_embd)
t("output.weight", n_vocab, n_embd)

w.write_header_to_file()
w.write_kv_data_to_file()
w.write_tensors_to_file()
w.close()
print(f"wrote {out}: vocab {n_vocab}")
