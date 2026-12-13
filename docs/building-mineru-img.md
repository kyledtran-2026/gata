# Building MinerU image from source

```
git clone https://github.com/opendatalab/MinerU.git
cd MinerU

# International (Hugging Face models) — use this unless you need ModelScope
docker build -t mineru:4 -f docker/global/Dockerfile .
```
