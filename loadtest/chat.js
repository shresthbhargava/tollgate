// One load test run: a warm-up, then a measured period, both at a fixed arrival rate, so runs
// are compared at equal load. Settings come from environment variables (see run.ps1).
import http from 'k6/http';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';

// On some laptops the Docker VM's clock steps by tens of seconds while k6 runs, and k6 times
// requests with that clock: the requests in flight at that moment get impossible timings, longer
// than the 30 s timeout after which k6 would have cancelled them. Those are counted and left out
// of latency_clean; everything else is kept. The raw http_req_duration is reported too.
const TIMEOUT_MS = 30000;
const latencyClean = new Trend('latency_clean', true);
const impossibleTimings = new Counter('impossible_timings');

const TARGET = __ENV.TARGET;                     // full URL of a chat completions endpoint
const KEY = __ENV.KEY || 'unused';
const RATE = Number(__ENV.RATE || 200);          // requests per second
const SECONDS = Number(__ENV.SECONDS || 30);     // measured period
const WARMUP = Number(__ENV.WARMUP || 15);
const CACHE = __ENV.CACHE || 'off';              // value of X-Tollgate-Cache: "off" or "on"
const PROMPT = __ENV.PROMPT || 'unique';         // "same": one question repeated; "unique": always new
const NAME = __ENV.NAME || 'run';
// Enough virtual users that a slow answer never stops k6 from sending at the set rate.
const VUS = Math.max(50, Math.ceil(RATE * Number(__ENV.MAX_SECONDS_PER_REQUEST || 3)));

export const options = {
    discardResponseBodies: true,
    summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        warmup: {
            executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: `${WARMUP}s`,
            preAllocatedVUs: VUS, maxVUs: VUS,
        },
        measure: {
            executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: `${SECONDS}s`,
            startTime: `${WARMUP}s`, preAllocatedVUs: VUS, maxVUs: VUS,
        },
    },
    // Thresholds that always pass: they only make k6 report the measured period on its own.
    thresholds: {
        'http_req_duration{scenario:measure}': ['max>=0'],
        'http_req_failed{scenario:measure}': ['rate>=0'],
        'http_reqs{scenario:measure}': ['count>=0'],
        'dropped_iterations{scenario:measure}': ['count>=0'],
        'latency_clean{scenario:measure}': ['max>=0'],
        'impossible_timings{scenario:measure}': ['count>=0'],
    },
};

export default function () {
    const question = PROMPT === 'same'
        ? 'What are your opening hours?'
        : `What is ${__VU} times ${__ITER}, asked at ${Date.now()}?`;
    const response = http.post(TARGET, JSON.stringify({
        model: 'fast',
        temperature: 0,
        messages: [{ role: 'user', content: question }],
    }), {
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${KEY}`, 'X-Tollgate-Cache': CACHE },
        timeout: '30s',
    });
    check(response, { 'status 200': (r) => r.status === 200 });
    if (response.timings.duration > TIMEOUT_MS) {
        impossibleTimings.add(1);
    } else {
        latencyClean.add(response.timings.duration);
    }
}

export function handleSummary(data) {
    const metric = (name) => (data.metrics[name] || { values: {} }).values;
    const raw = metric('http_req_duration{scenario:measure}');
    const duration = metric('latency_clean{scenario:measure}');
    const result = {
        name: NAME,
        targetRate: RATE,
        seconds: SECONDS,
        requests: metric('http_reqs{scenario:measure}').count || 0,
        achievedRate: (metric('http_reqs{scenario:measure}').count || 0) / SECONDS,
        failedRate: metric('http_req_failed{scenario:measure}').rate || 0,
        droppedIterations: metric('dropped_iterations{scenario:measure}').count || 0,
        impossibleTimings: metric('impossible_timings{scenario:measure}').count || 0,
        rawP95: raw['p(95)'],
        ms: {
            avg: duration.avg, p50: duration.med, p90: duration['p(90)'], p95: duration['p(95)'],
            p99: duration['p(99)'], max: duration.max,
        },
    };
    return {
        [`/results/${NAME}.json`]: JSON.stringify(result, null, 2),
        stdout: `${NAME}: ${result.requests} requests, ${result.achievedRate.toFixed(1)}/s, `
            + `p50 ${(duration.med || 0).toFixed(1)} ms, p95 ${(duration['p(95)'] || 0).toFixed(1)} ms, `
            + `p99 ${(duration['p(99)'] || 0).toFixed(1)} ms, failed ${(result.failedRate * 100).toFixed(2)}%, `
            + `impossible timings left out ${result.impossibleTimings}\n`,
    };
}
