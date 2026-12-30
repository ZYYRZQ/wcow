import { formatLog } from "./server-log-format.mjs";

const WRAPPED = Symbol.for("wcow.serverLogger");

function writeLog(level, args) {
  process.stdout.write(`${JSON.stringify(formatLog(level, args))}\n`);
}

if (!console[WRAPPED]) {
  console[WRAPPED] = true;
  console.debug = (...args) => writeLog("debug", args);
  console.info = (...args) => writeLog("info", args);
  console.log = (...args) => writeLog("log", args);
  console.warn = (...args) => writeLog("warn", args);
  console.error = (...args) => writeLog("error", args);
}
