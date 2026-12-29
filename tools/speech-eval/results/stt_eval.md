| Model | File | Real Hindi speech WER | CER | Synthetic commands WER | CER | Speed* |
|---|---|---|---|---|---|---|
| ggml-hindi-small-collabora-q5_1.bin | 190 MB | 99.1% | 91.6% | 225.0% | 266.5% | 0.33x |
| ggml-hindi-small-vaani-q5_1.bin | 190 MB | 22.3% | 10.1% | 11.0% | 3.5% | 0.29x |
| ggml-hindi-small-vasista22-q5_1.bin | 190 MB | 12.7% | 5.8% | 4.0% | 1.9% | 0.27x |
| ggml-small-q5_1.bin | 190 MB | 59.3% | 35.2% | 37.0% | 20.8% | 0.29x |
| ggml-large-v3-turbo-q5_0.bin | 574 MB | 28.5% | 12.8% | 14.0% | 11.9% | 1.12x |
| ggml-medium-q5_0.bin | 539 MB | 42.0% | 20.3% | 22.0% | 14.6% | 0.76x |

Decoding flags: `-bs 1 -bo 1 -nf`.
\* Processing time divided by audio length on the development machine with 8 threads (includes model load for each file). Lower is faster. It ranks the models; it is not the speed on the phone.
