const fs = require('node:fs');
const { performance } = require('node:perf_hooks');

function createProgress(stage, total, file = process.env.ZHUOYU_BRANCH_PROGRESS_FILE, now = () => performance.now()) {
  if (!file) return () => {};
  const pending = file + '.' + process.pid + '.tmp';
  const base = Number(process.env.ZHUOYU_BRANCH_PROGRESS_BASE || 0);
  const grandTotal = Number(process.env.ZHUOYU_BRANCH_PROGRESS_TOTAL || total);
  let completed = 0;
  let lastWrite;
  function publish(at) {
    const reportedDone = Math.min(grandTotal, base + completed);
    fs.writeFileSync(pending, JSON.stringify({ stage, completed: reportedDone, total: grandTotal }), { mode: 0o600 });
    fs.renameSync(pending, file);
    lastWrite = at;
  }
  publish(now());
  return count => {
    completed += count;
    const at = now();
    if (completed >= total || at - lastWrite >= 500) publish(at);
  };
}

module.exports = { createProgress };
