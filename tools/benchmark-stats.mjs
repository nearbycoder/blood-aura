// Nearest-rank p99 equals the maximum for fewer than 100 samples. Use 1,000
// measured frames by default to resolve the upper 1% separately for each world.
export const DEFAULT_FRAMES = 1000;

export function round(value, digits = 3) {
  const factor = 10 ** digits;
  return Math.round(value * factor) / factor;
}

function percentile(sortedValues, p) {
  if (!sortedValues.length) return 0;
  const index = Math.min(sortedValues.length - 1, Math.max(0, Math.ceil((p / 100) * sortedValues.length) - 1));
  return sortedValues[index];
}

export function summarizeMicros(samplesUs) {
  const count = samplesUs.length;
  if (!count) {
    return { count: 0, meanUs: 0, minUs: 0, p50Us: 0, p95Us: 0, p99Us: 0, maxUs: 0, stdDevUs: 0 };
  }
  const sortedSamples = [...samplesUs].sort((a, b) => a - b);
  const sum = samplesUs.reduce((total, value) => total + value, 0);
  const mean = sum / count;
  const variance = samplesUs.reduce((total, value) => total + (value - mean) ** 2, 0) / count;
  return {
    count,
    meanUs: round(mean),
    minUs: round(sortedSamples[0]),
    p50Us: round(percentile(sortedSamples, 50)),
    p95Us: round(percentile(sortedSamples, 95)),
    p99Us: round(percentile(sortedSamples, 99)),
    maxUs: round(sortedSamples[count - 1]),
    stdDevUs: round(Math.sqrt(variance)),
  };
}
