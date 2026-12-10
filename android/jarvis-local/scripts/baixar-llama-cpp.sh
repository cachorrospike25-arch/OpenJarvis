#!/usr/bin/env bash
# Baixa o código do llama.cpp usado pelo Jarvis (fixado e conferido por hash).
# Vem do pacote llama-cpp-python 0.3.38 no PyPI, que traz o llama.cpp em vendor/.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://files.pythonhosted.org/packages/6c/50/e3eba8a25c3927659da15d80bdc3f5ce8692f4f7cda16eeabde5185e1164/llama_cpp_python-0.3.38.tar.gz"
SHA256="0570c9736b5e2a239b651da18687238eeba7fc2369dcdfd8cbb009dc1321e23f"
[ -f third_party/llama.cpp/include/llama.h ] && { echo "llama.cpp já está em third_party/"; exit 0; }
mkdir -p third_party
tmp="$(mktemp -d)"
curl -fsSL "$URL" -o "$tmp/src.tar.gz"
echo "$SHA256  $tmp/src.tar.gz" | sha256sum -c -
tar xzf "$tmp/src.tar.gz" -C "$tmp"
mv "$tmp/llama_cpp_python-0.3.38/vendor/llama.cpp" third_party/llama.cpp
rm -rf "$tmp"
echo "llama.cpp pronto em third_party/llama.cpp"
