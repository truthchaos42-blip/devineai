const { app, BrowserWindow, dialog, shell } = require('electron');
const { spawn } = require('child_process');
const fs = require('fs');
const http = require('http');
const net = require('net');
const path = require('path');

const ROOT_DIR = path.resolve(__dirname, '..');
const LOG_PATH = app.isPackaged
  ? path.join(app.getPath('userData'), 'traceshield.log')
  : path.join(__dirname, 'traceshield.log');
let serverProcess = null;
let mainWindow = null;
let serverStderr = '';

function log(message) {
  const line = `[${new Date().toISOString()}] ${message}\n`;
  try {
    fs.appendFileSync(LOG_PATH, line, 'utf8');
  } catch {
    // ignore logging failure
  }
}

function findFreePort(preferredPort = 3000) {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.on('error', () => {
      const fallback = net.createServer();
      fallback.unref();
      fallback.on('error', reject);
      fallback.listen(0, '127.0.0.1', () => {
        const addr = fallback.address();
        const port = typeof addr === 'object' && addr ? addr.port : 3001;
        fallback.close(() => resolve(port));
      });
    });
    server.listen(preferredPort, '127.0.0.1', () => {
      server.close(() => resolve(preferredPort));
    });
  });
}

function resolveNodeExecutable() {
  const candidates = [
    process.env.NODE_BINARY,
    'C:\\Program Files\\nodejs\\node.exe',
    'C:\\Program Files (x86)\\nodejs\\node.exe',
  ].filter(Boolean);

  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) {
      return { command: candidate, useElectronAsNode: false };
    }
  }
  return { command: process.execPath, useElectronAsNode: true };
}

function startLocalServer(port) {
  const bundledServer = path.join(ROOT_DIR, 'dist-electron', 'server.mjs');
  const distIndex = path.join(ROOT_DIR, 'dist', 'index.html');
  const useBundled = app.isPackaged || fs.existsSync(bundledServer);
  const useProd = useBundled || fs.existsSync(distIndex);

  const env = {
    ...process.env,
    PORT: String(port),
    NODE_ENV: useProd ? 'production' : 'development',
    DISABLE_HMR: 'true',
    TRACESHIELD_DIST_DIR: path.join(ROOT_DIR, 'dist'),
    TRACESHIELD_DATA_DIR: app.isPackaged ? app.getPath('userData') : ROOT_DIR,
  };

  let command;
  let args;
  if (useBundled) {
    command = process.execPath;
    args = [bundledServer];
    env.ELECTRON_RUN_AS_NODE = '1';
  } else {
    const resolved = resolveNodeExecutable();
    command = resolved.command;
    if (resolved.useElectronAsNode) {
      env.ELECTRON_RUN_AS_NODE = '1';
    }
    const tsxCli = path.join(ROOT_DIR, 'node_modules', 'tsx', 'dist', 'cli.mjs');
    const serverEntry = path.join(ROOT_DIR, 'server.ts');
    args = fs.existsSync(tsxCli) ? [tsxCli, serverEntry] : [serverEntry];
  }

  log(`Starting local server on port ${port} (prod=${useProd}, bundled=${useBundled})`);

  serverProcess = spawn(command, args, {
    cwd: app.isPackaged ? app.getPath('userData') : ROOT_DIR,
    env,
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  serverProcess.stdout.on('data', (chunk) => {
    const text = chunk.toString().trim();
    if (text) log(`[server] ${text}`);
  });

  serverProcess.stderr.on('data', (chunk) => {
    const text = chunk.toString();
    serverStderr = (serverStderr + text).slice(-4000);
    if (text.trim()) log(`[server:err] ${text.trim()}`);
  });

  serverProcess.on('exit', (code) => {
    if (code !== null && code !== 0 && !app.isQuitting) {
      log(`Local server exited with code ${code}`);
    }
    serverProcess = null;
  });
}

function waitForServer(url, timeoutMs = 20000) {
  const startedAt = Date.now();
  return new Promise((resolve, reject) => {
    const check = () => {
      if (!serverProcess) {
        reject(new Error(`Local server exited early.\n${serverStderr}`));
        return;
      }
      const req = http.get(url, (res) => {
        res.resume();
        if (res.statusCode && res.statusCode < 500) {
          resolve();
        } else if (Date.now() - startedAt > timeoutMs) {
          reject(new Error(`Server responded with HTTP ${res.statusCode}`));
        } else {
          setTimeout(check, 200);
        }
      });
      req.on('error', () => {
        if (Date.now() - startedAt > timeoutMs) {
          reject(new Error(`Timed out waiting for local server at ${url}.\n${serverStderr}`));
        } else {
          setTimeout(check, 200);
        }
      });
      req.setTimeout(1500, () => {
        req.destroy();
      });
    };
    check();
  });
}

function stopLocalServer() {
  if (!serverProcess) return;
  const proc = serverProcess;
  serverProcess = null;
  try {
    if (process.platform === 'win32' && proc.pid) {
      // Kill the entire tsx -> node Express process tree so port 3000 is never left orphaned
      spawn('taskkill', ['/pid', String(proc.pid), '/T', '/F'], {
        windowsHide: true,
        stdio: 'ignore',
      });
    } else {
      proc.kill();
    }
  } catch {
    // ignore
  }
}

async function createWindow() {
  if (app.isPackaged) {
    fs.mkdirSync(app.getPath('userData'), { recursive: true });
  }
  try {
    fs.writeFileSync(LOG_PATH, '', 'utf8');
  } catch {
    // ignore
  }

  const port = await findFreePort(Number(process.env.PORT) || 3000);
  const appUrl = `http://127.0.0.1:${port}`;

  startLocalServer(port);
  await waitForServer(`${appUrl}/api/health`);

  mainWindow = new BrowserWindow({
    title: 'TraceShield by DevineAI',
    icon: path.join(__dirname, 'icon.png'),
    width: 1400,
    height: 900,
    minWidth: 960,
    minHeight: 640,
    show: true,
    center: true,
    backgroundColor: '#020617',
    autoHideMenuBar: true,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
    },
  });

  mainWindow.webContents.on('did-fail-load', (_event, errorCode, errorDescription, validatedURL) => {
    log(`did-fail-load: ${errorCode} ${errorDescription} (${validatedURL})`);
  });

  mainWindow.webContents.on('did-finish-load', () => {
    log(`did-finish-load: visible=${mainWindow?.isVisible()} title=${mainWindow?.getTitle()}`);
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.show();
      mainWindow.focus();
    }
  });

  mainWindow.webContents.on('console-message', (_event, level, message) => {
    if (level >= 2) {
      log(`[renderer:${level}] ${message}`);
    }
  });

  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('http://') || url.startsWith('https://')) {
      shell.openExternal(url);
    }
    return { action: 'deny' };
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });

  log(`Loading ${appUrl}`);
  await mainWindow.loadURL(appUrl);
}

const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });

  app.whenReady().then(async () => {
    try {
      await createWindow();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      log(`FATAL: ${msg}`);
      dialog.showErrorBox('TraceShield Failed to Start', msg);
      stopLocalServer();
      app.quit();
    }
  });
}

app.on('before-quit', () => {
  app.isQuitting = true;
  stopLocalServer();
});

app.on('window-all-closed', () => {
  stopLocalServer();
  if (process.platform !== 'darwin') {
    app.quit();
  }
});
