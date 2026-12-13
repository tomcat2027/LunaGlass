export interface AudioTrack {
  id: string;
  sourceId: string;
  sourceType: string;
  title: string;
  artist: string;
  album: string;
  durationMs: number;
  coverUri?: string | null;
  codec: string;
  bitDepth: number;
  sampleRateHz: number;
  isFavorite: boolean;
}

export interface PlaybackState {
  currentTrack: AudioTrack | null;
  queue: AudioTrack[];
  currentIndex: number;
  isPlaying: boolean;
  isBuffering: boolean;
  positionMs: number;
  durationMs: number;
  volumePercent: number;
}

export interface ScanProgress {
  isScanning: boolean;
  sourceName: string;
  scannedCount: number;
  currentItem: string;
  lastError?: string | null;
}

export interface SourceFormPayload {
  name: string;
  type: 'SMB' | 'WEBDAV' | 'SUBSONIC';
  host: string;
  port?: number | null;
  shareOrRootPath: string;
  username: string;
  password: string;
  domain?: string;
}

export interface SavedSource {
  id: string;
  name: string;
  type: string;
  host: string;
  isOnline: boolean;
  trackCount: number;
}
