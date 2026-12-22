# Gap-fill decoder provenance

`fgo_crypto.py` is a vendored copy of `core/fgo_crypto.py` from
[D1siDe/fgo-scene-translator](https://github.com/D1siDe/fgo-scene-translator)
at commit `8bc393af8ab04d2bca400a934f9c9098366b6450`. The upstream project
is MIT-licensed; its license text is retained in `LICENSE.D1siDe.txt`.

The upstream README credits [`hexstr/FGOAssetsModifyTool`](https://github.com/hexstr/FGOAssetsModifyTool)
for the original bundle/script cipher implementation. The upstream project
does not state a license for that original repository. This vendored copy is
used only by the local, operator-run gap-fill decoder; review the crypto
provenance before redistributing the tool or its derivative code.

`decode.py` and the Node gap-fill orchestration are local additions. They do
not include game keys, game scripts, credentials, or account data.
