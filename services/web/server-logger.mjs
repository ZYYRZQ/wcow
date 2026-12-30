import { formatLog } from "./server-log-format.mjs";

const WRAPPED = Symbol.for("wcow.serverLogger");
const PROCESS_WRAPPED = Symbol.for("wcow.serverLoggerProcess");

function writeLog(level, args, onWritten) {
  const line = `${JSON.stringify(formatLog(level, args))}\n`;
  if (onWritten) {
    process.stdout.write(line, onWritten);
    return;
  }
  process.stdout.write(line);
}

if (!console[WRAPPED]) {
  console[WRAPPED] = true;
  console.debug = (...args) => writeLog("debug", args);
  console.info = (...args) => writeLog("info", args);
  console.log = (...args) => writeLog("log", args);
  console.warn = (...args) => writeLog("warn", args);
  console.error = (...args) => writeLog("error", args);
}

if (!process[PROCESS_WRAPPED]) {
  process[PROCESS_WRAPPED] = true;
  process.on("uncaughtException", (error) => {
    writeLog("error", [error], () => process.exit(1));
  });
  process.on("unhandledRejection", (reason) => {
    const error = reason instanceof Error ? reason : new Error(String(reason));
    writeLog("error", [error], () => process.exit(1));
  });
}
