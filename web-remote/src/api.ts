import type { AudioTrack, PlaybackState, SavedSource, ScanProgress, SourceFormPayload } from './types';

function safeStorageGet(key: string): string {
  try {
    return localStorage.getItem(key) || '';
  } catch {
    return '';
  }
}

function safeStorageSet(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    // Ignore storage quota / private-mode errors
  }
}

export function getAuthToken(): string {
  const params = new URLSearchParams(window.location.search);
  const fromUrl = params.get('token')?.trim();
  if (fromUrl) {
    safeStorageSet('aura_token', fromUrl);
    return fromUrl;
  }
  return safeStorageGet('aura_token');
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
    return { ok: res.ok, unauthorized: res.status === 401 || res.status === 403 };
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
    return Array.isArray(data?.tracks) ? data.tracks : [];
  } catch {
    return [];
  }
}

export async function listSources(): Promise<SavedSource[]> {
  try {
    const res = await fetch('/api/sources', { headers: authHeaders() });
    if (!res.ok) return [];
    const data = await res.json();
    return Array.isArray(data) ? data : [];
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
    if (res.status === 401 || res.status === 403) {
      return { success: false, message: '配对码已失效，请重新扫描电视上的二维码' };
    }
    if (!res.ok) {
      return { success: false, message: `请求失败（HTTP ${res.status}）` };
    }
    const data = await res.json();
    if (!data || typeof data !== 'object' || typeof data.success !== 'boolean') {
      return { success: false, message: '电视返回了无效响应' };
    }
    return {
      success: data.success,
      message: typeof data.message === 'string' ? data.message : (data.success ? '连接成功' : '连接失败')
    };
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
  private reconnectAttempts = 0;
  private unauthorized = false;
  private disposed = false;

  constructor(
    private onPlayback: (state: PlaybackState) => void,
    private onScan: (progress: ScanProgress) => void,
    private onConnectedChange: (connected: boolean) => void,
    private onUnauthorized: () => void,
    private onIpHint: (visible: boolean) => void = () => {}
  ) {
    document.addEventListener('visibilitychange', this.handleVisibility);
  }

  private handleVisibility = () => {
    if (
      !this.disposed &&
      !this.unauthorized &&
      document.visibilityState === 'visible' &&
      (!this.ws || (this.ws.readyState !== WebSocket.OPEN && this.ws.readyState !== WebSocket.CONNECTING))
    ) {
      this.connect();
    }
  };

  connect() {
    if (this.disposed || this.ws?.readyState === WebSocket.OPEN ||
        this.ws?.readyState === WebSocket.CONNECTING) return;
    this.unauthorized = false;
    this.clearTimer();
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const token = encodeURIComponent(getAuthToken());
    const url = `${proto}//${window.location.host}/ws?progress=1&token=${token}`;

    try {
      const socket = new WebSocket(url);
      this.ws = socket;
      let snapshot: PlaybackState | null = null;
      const current = () => !this.disposed && this.ws === socket;
      socket.onopen = () => {
        if (!current()) return;
        this.reconnectAttempts = 0;
        this.onIpHint(false);
        this.onConnectedChange(true);
      };
      socket.onclose = (event) => {
        if (!current()) return;
        this.ws = null;
        this.onConnectedChange(false);
        if (event?.code === 1008) {
          this.unauthorized = true;
          this.onUnauthorized();
        } else {
          this.scheduleReconnect();
        }
      };
      socket.onerror = () => { if (current()) this.onConnectedChange(false); };
      socket.onmessage = (evt) => {
        if (!current()) return;
        try {
          const msg = JSON.parse(evt.data);
          if (!msg || typeof msg !== 'object') return;
          if (msg.type === 'playback_state' && msg.playback && typeof msg.playback === 'object') {
            snapshot = msg.playback as PlaybackState;
            this.onPlayback(snapshot);
          }
          if (msg.type === 'playback_progress' && snapshot &&
              Number.isFinite(msg.positionMs) && Number.isFinite(msg.durationMs) &&
              msg.positionMs >= 0 && msg.durationMs >= 0) {
            this.onPlayback({ ...snapshot, positionMs: msg.positionMs, durationMs: msg.durationMs });
          }
          if (msg.type === 'scan_progress' && msg.scan && typeof msg.scan === 'object') {
            this.onScan(msg.scan);
          }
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
      try {
        this.ws.send(JSON.stringify(command));
        return true;
      } catch {
        return false;
      }
    }
    return false;
  }

  dispose() {
    this.disposed = true;
    this.clearTimer();
    document.removeEventListener('visibilitychange', this.handleVisibility);
    const socket = this.ws;
    this.ws = null;
    try {
      socket?.close();
    } catch {
      // ignore
    }
  }

  private scheduleReconnect() {
    if (this.disposed) return;
    this.clearTimer();
    const delayMs = Math.min(2000 * Math.pow(2, this.reconnectAttempts), 30000);
    this.reconnectAttempts = Math.min(this.reconnectAttempts + 1, 10);
    if (this.reconnectAttempts >= 3) this.onIpHint(true);
    this.reconnectTimer = window.setTimeout(() => this.connect(), delayMs);
  }

  private clearTimer() {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }
}

export type BrowseKind = 'albums' | 'artists' | 'folders';
export type BrowseGroup = { name: string; sourceId?: string | null; count: number };
export type BrowseTrack = Pick<AudioTrack, 'id' | 'title' | 'artist' | 'album' | 'durationMs'>;

export async function browseLibrary(kind: BrowseKind, group: BrowseGroup | null, signal?: AbortSignal) {
  const params = new URLSearchParams();
  if (group) {
    params.set(kind.slice(0, -1), group.name);
    if (group.sourceId) params.set('sourceId', group.sourceId);
  }
  const path = group ? 'tracks?' + params.toString() : kind;
  const res = await fetch('/api/library/' + path, { headers: authHeaders(), signal });
  if (!res.ok) throw new Error('无法读取曲库');
  const rows = await res.json();
  if (!Array.isArray(rows)) throw new Error('曲库响应无效');
  return rows as (BrowseGroup | BrowseTrack)[];
}

export function groupCommand(rows: BrowseTrack[], next: boolean) {
  return { action: next ? 'enqueueTracks' : 'playTracks', trackIds: rows.map(row => row.id) };
}
