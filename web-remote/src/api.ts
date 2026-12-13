import type { AudioTrack, PlaybackState, SavedSource, ScanProgress, SourceFormPayload } from './types';

export function getAuthToken(): string {
  const params = new URLSearchParams(window.location.search);
  const fromUrl = params.get('token');
  if (fromUrl) {
    localStorage.setItem('aura_token', fromUrl);
    return fromUrl;
  }
  return localStorage.getItem('aura_token') || '';
}

function authHeaders(): HeadersInit {
  return {
    'Content-Type': 'application/json',
    'X-Aura-Token': getAuthToken()
  };
}

export async function pingServer(): Promise<{ ok: boolean; unauthorized: boolean }> {
  try {
    const res = await fetch('/api/ping', { headers: authHeaders() });
    return { ok: res.ok, unauthorized: res.status === 401 };
  } catch {
    return { ok: false, unauthorized: false };
  }
}

export async function searchLibrary(query: string, signal?: AbortSignal): Promise<AudioTrack[]> {
  try {
    const res = await fetch(`/api/library/search?q=${encodeURIComponent(query)}`, {
      signal,
      headers: authHeaders()
    });
    if (!res.ok) return [];
    const data = await res.json();
    return data.tracks || [];
  } catch {
    return [];
  }
}

export async function listSources(): Promise<SavedSource[]> {
  try {
    const res = await fetch('/api/sources', { headers: authHeaders() });
    if (!res.ok) return [];
    return res.json();
  } catch {
    return [];
  }
}

export async function deleteSource(id: string): Promise<boolean> {
  try {
    const res = await fetch(`/api/sources/${encodeURIComponent(id)}`, {
      method: 'DELETE',
      headers: authHeaders()
    });
    return res.ok;
  } catch {
    return false;
  }
}

export async function testSourceConnection(payload: SourceFormPayload): Promise<{ success: boolean; message: string }> {
  try {
    const res = await fetch('/api/sources/test', {
      method: 'POST',
      headers: authHeaders(),
      body: JSON.stringify(payload)
    });
    if (res.status === 401) {
      return { success: false, message: '配对码已失效，请重新扫描电视上的二维码' };
    }
    if (!res.ok) {
      return { success: false, message: `请求失败（HTTP ${res.status}）` };
    }
    return res.json();
  } catch {
    return { success: false, message: '无法连接电视，请确认手机与电视在同一 Wi-Fi' };
  }
}

export async function saveSource(payload: SourceFormPayload): Promise<boolean> {
  try {
    const res = await fetch('/api/sources', {
      method: 'POST',
      headers: authHeaders(),
      body: JSON.stringify(payload)
    });
    return res.ok;
  } catch {
    return false;
  }
}

export async function uploadLyrics(trackId: string, lrcContent: string): Promise<boolean> {
  try {
    const res = await fetch('/api/lyrics/upload', {
      method: 'POST',
      headers: authHeaders(),
      body: JSON.stringify({ trackId, lrcContent })
    });
    return res.ok;
  } catch {
    return false;
  }
}

/**
 * WebSocket client with automatic visibilitychange silent reconnect for mobile lock-screen resume.
 */
export class AuraWsClient {
  private ws: WebSocket | null = null;
  private reconnectTimer: number | null = null;
  private disposed = false;

  constructor(
    private onPlayback: (state: PlaybackState) => void,
    private onScan: (progress: ScanProgress) => void,
    private onConnectedChange: (connected: boolean) => void,
    private onUnauthorized: () => void
  ) {
    document.addEventListener('visibilitychange', this.handleVisibility);
  }

  private handleVisibility = () => {
    if (!this.disposed && document.visibilityState === 'visible' && (!this.ws || this.ws.readyState !== WebSocket.OPEN)) {
      this.connect();
    }
  };

  connect() {
    if (this.disposed || this.ws?.readyState === WebSocket.OPEN ||
        this.ws?.readyState === WebSocket.CONNECTING) return;
    this.clearTimer();
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const token = encodeURIComponent(getAuthToken());
    const url = `${proto}//${window.location.host}/ws?progress=1&token=${token}`;

    try {
      const socket = new WebSocket(url);
      this.ws = socket;
      let snapshot: PlaybackState | null = null;
      const current = () => !this.disposed && this.ws === socket;
      socket.onopen = () => { if (current()) this.onConnectedChange(true); };
      socket.onclose = (event) => {
        if (!current()) return;
        this.ws = null;
        this.onConnectedChange(false);
        if (event.code === 1008) this.onUnauthorized();
        else this.scheduleReconnect();
      };
      socket.onerror = () => { if (current()) this.onConnectedChange(false); };
      socket.onmessage = (evt) => {
        if (!current()) return;
        try {
          const msg = JSON.parse(evt.data);
          if (msg.type === 'playback_state' && msg.playback) {
            snapshot = msg.playback as PlaybackState;
            this.onPlayback(snapshot);
          }
          if (msg.type === 'playback_progress' && snapshot &&
              Number.isFinite(msg.positionMs) && Number.isFinite(msg.durationMs)) {
            this.onPlayback({ ...snapshot, positionMs: msg.positionMs, durationMs: msg.durationMs });
          }
          if (msg.type === 'scan_progress' && msg.scan) this.onScan(msg.scan);
        } catch {
          // ignore malformed frame
        }
      };
    } catch {
      this.scheduleReconnect();
    }
  }

  send(command: Record<string, unknown>): boolean {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(command));
      return true;
    }
    return false;
  }

  dispose() {
    this.disposed = true;
    this.clearTimer();
    document.removeEventListener('visibilitychange', this.handleVisibility);
    try {
      this.ws?.close();
    } catch {
      // ignore
    }
  }

  private scheduleReconnect() {
    if (this.disposed) return;
    this.clearTimer();
    this.reconnectTimer = window.setTimeout(() => this.connect(), 2000);
  }

  private clearTimer() {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }
}
