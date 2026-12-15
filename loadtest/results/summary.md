# Load test results

Machine: 12th Gen Intel(R) Core(TM) i5-12450HX, 8 cores, 16 GB RAM. Everything (gateway, PostgreSQL, Redis, Kafka, the fake provider and k6) runs on this one laptop in Docker, so these numbers are a floor, not a server benchmark.

The fake provider answers in a fixed 300 ms. Latencies are k6's, measured after a warm-up. "Left out": timings longer than the 30 s client timeout, which can't be real; on this laptop the Docker VM's clock steps while k6 runs (a direct call to the fake provider shows the same). They are counted, not hidden.

| Run | Target rate | Achieved | p50 | p95 | p99 | Failed | Dropped | Left out |
|---|---|---|---|---|---|---|---|---|
| direct-200 | 200/s | 200.0/s | 300.7 ms | 301.2 ms | 301.7 ms | 0.00% | 0 | 38 |
| gateway-200 | 200/s | 200.0/s | 303.2 ms | 305.1 ms | 308.5 ms | 0.00% | 0 | 47 |
| exact-hits-200 | 200/s | 200.0/s | 1.4 ms | 2.8 ms | 5.7 ms | 0.00% | 0 | 0 |
| gateway-200-no-key-cache | 200/s | 200.0/s | 304.3 ms | 308.0 ms | 315.7 ms | 0.00% | 0 | 49 |
| hang-no-breaker-20 | 20/s | 20.0/s | 2,309.1 ms | 2,914.0 ms | 2,915.6 ms | 0.00% | 0 | 4 |
| hang-with-breaker-20 | 20/s | 20.0/s | 307.7 ms | 311.3 ms | 315.9 ms | 0.00% | 0 | 3 |
| throughput-300 | 300/s | 300.1/s | 304.5 ms | 309.4 ms | 329.4 ms | 0.00% | 0 | 43 |
| throughput-600 | 600/s | 600.1/s | 303.9 ms | 314.1 ms | 355.1 ms | 0.00% | 0 | 100 |
| throughput-900 | 900/s | 900.1/s | 304.2 ms | 364.6 ms | 483.9 ms | 0.00% | 0 | 124 |
| throughput-1200 | 1200/s | 1,170.4/s | 465.7 ms | 1,019.2 ms | 1,785.9 ms | 0.00% | 593 | 191 |
| direct-1200 | 1200/s | 1,200.1/s | 300.7 ms | 301.4 ms | 307.6 ms | 0.00% | 0 | 201 |
| semantic-misses-20-before-fix | 20/s | 20.0/s | 420.4 ms | 487.7 ms | 517.1 ms | 0.00% | 0 | 4 |
| semantic-misses-40-before-fix | 40/s | 40.0/s | 1,659.2 ms | 3,058.4 ms | 3,249.8 ms | 0.00% | 0 | 6 |
| semantic-misses-80-before-fix | 80/s | 80.0/s | 5,344.4 ms | 6,494.9 ms | 6,571.4 ms | 0.00% | 0 | 12 |
| gateway-20 | 20/s | 20.0/s | 307.7 ms | 312.2 ms | 315.0 ms | 0.00% | 0 | 4 |
| semantic-misses-20 | 20/s | 20.0/s | 370.5 ms | 404.5 ms | 442.8 ms | 0.00% | 0 | 3 |
| semantic-misses-40 | 40/s | 40.0/s | 369.9 ms | 420.0 ms | 496.0 ms | 0.00% | 0 | 6 |
| semantic-misses-80 | 80/s | 80.0/s | 349.1 ms | 419.4 ms | 466.8 ms | 0.00% | 0 | 12 |
