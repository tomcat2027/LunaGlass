import { useEffect, useMemo, useRef, useState } from 'preact/hooks';
import {
  AuraWsClient, browseLibrary, groupCommand,
  type BrowseKind, type BrowseGroup, type BrowseTrack,
  deleteSource,
  listSources,
  pingServer,
  saveSource,
  searchLibrary,
  testSourceConnection,
  uploadLyrics
} from './api';
import { AudioTrack, PlaybackState, SavedSource, ScanProgress, SourceFormPayload } from './types';

type Tab = 'remote' | 'library' | 'queue' | 'sources';

function formatMs(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(totalSec / 60);
  const s = totalSec % 60;
  return `${m}:${s.toString().padStart(2, '0')}`;
}

function isHttpCover(uri?: string | null): boolean {
  return !!uri && (uri.startsWith('http://') || uri.startsWith('https://'));
}

const LOSSLESS_CODECS = ['FLAC', 'DSD', 'DSF', 'DFF', 'ALAC', 'WAV', 'APE', 'AIFF', 'WV'];

function isLosslessCodec(codec?: string | null): boolean {
  if (!codec) return false;
  const upper = codec.toUpperCase();
  return LOSSLESS_CODECS.some((format) => upper.includes(format));
}

export function App() {
  const [tab, setTab] = useState<Tab>('remote');
  const [ipHint, setIpHint] = useState(false);
  const [connected, setConnected] = useState(false);
  const [authExpired, setAuthExpired] = useState(false);
  const [playback, setPlayback] = useState<PlaybackState | null>(null);
  const [scan, setScan] = useState<ScanProgress | null>(null);
  const [coverBroken, setCoverBroken] = useState(false);

  const [isDraggingProgress, setIsDraggingProgress] = useState(false);
  const [dragPosMs, setDragPosMs] = useState(0);
  const [isDraggingVol, setIsDraggingVol] = useState(false);
  const [dragVol, setDragVol] = useState(50);

  const [kind, setKind] = useState<BrowseKind | null>('albums');
  const [group, setGroup] = useState<BrowseGroup | null>(null);
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<AudioTrack[]>([]);
  const [loadingLib, setLoadingLib] = useState(false);

  const [savedSources, setSavedSources] = useState<SavedSource[]>([]);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [sourceForm, setSourceForm] = useState<SourceFormPayload>({
    name: '家庭音乐库',
    type: 'SUBSONIC',
    host: '',
    shareOrRootPath: '',
    username: '',
    password: ''
  });
  const [testMsg, setTestMsg] = useState('');
  const [toast, setToast] = useState<string | null>(null);

  const wsRef = useRef<AuraWsClient | null>(null);
  const toastTimer = useRef<number | null>(null);

  const showToast = (msg: string) => {
    setToast(msg);
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToast(null), 1900);
  };

  useEffect(() => {
    pingServer().then((r) => {
      if (r.unauthorized) setAuthExpired(true);
    });
    listSources().then(setSavedSources);

    const client = new AuraWsClient(
      (state) => setPlayback(state),
      (progress) => {
        setScan(progress);
        if (!progress.isScanning) {
          listSources().then(setSavedSources);
        }
      },
      (isConn) => {
        setConnected(isConn);
        if (isConn) setAuthExpired(false);
      },
      () => setAuthExpired(true), setIpHint
    );
    wsRef.current = client;
    client.connect();
    return () => client.dispose();
  }, []);

  useEffect(() => {
    setCoverBroken(false);
  }, [playback?.currentTrack?.coverUri]);

  // Debounced library search
  useEffect(() => {
    if (tab !== 'library' || kind) return;
    const controller = new AbortController();
    setLoadingLib(true);
    const timer = window.setTimeout(() => {
      searchLibrary(query, controller.signal).then((list) => {
        if (controller.signal.aborted) return;
        setResults(list);
        setLoadingLib(false);
      });
    }, 200);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [tab, query, kind]);

  useEffect(() => {
    if (tab === 'sources') {
      listSources().then(setSavedSources);
    }
  }, [tab]);

  const send = (cmd: Record<string, unknown>, feedback?: string) => {
    const ok = wsRef.current?.send(cmd);
    if (!ok) {
      showToast('电视连接中，请稍后再试');
      return;
    }
    if (feedback) showToast(feedback);
  };

  const queueSize = playback?.queue?.length ?? 0;

  // Progress frames reuse the queue reference. Only rebuild rows on structural changes.
  const queueRows = useMemo(() => {
    if (tab !== 'queue') return null;
    return (playback?.queue || []).map((t, idx) => {
      const isCurrent = idx === playback?.currentIndex;
      return (
        <div
          key={`${t.id}_${idx}`}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '8px',
            padding: '10px 12px',
            marginBottom: '6px',
            borderRadius: '14px',
            background: isCurrent ? 'rgba(230,200,140,0.12)' : 'rgba(255,255,255,0.035)',
            border: isCurrent ? '1px solid rgba(230,200,140,0.38)' : '1px solid rgba(255,255,255,0.06)'
          }}
        >
          <div
            onClick={() => send({ action: 'queueSkip', queueIndex: idx }, `切至《${t.title}》`)}
            style={{ flex: 1, minWidth: 0, cursor: 'pointer' }}
          >
            <div style={{ fontSize: '14px', fontWeight: isCurrent ? 600 : 400, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
              {isCurrent ? '▶ ' : ''}{t.title}
            </div>
            <div style={{ fontSize: '12px', opacity: 0.62, marginTop: '2px', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
              {t.artist}
            </div>
          </div>
          {idx > 0 && (
            <button
              onClick={() => send({ action: 'queueMove', fromIndex: idx, toIndex: idx - 1 })}
              style={iconActionBtn}
              aria-label="上移"
            >
              ↑
            </button>
          )}
          <button
            onClick={() => send({ action: 'queueRemove', queueIndex: idx }, '已从队列移除')}
            style={{ ...iconActionBtn, color: '#ff8a8a' }}
            aria-label="移除"
          >
            ✕
          </button>
        </div>
      );
    });
  }, [tab, playback?.queue, playback?.currentIndex]);

  const displayedPosMs = isDraggingProgress ? dragPosMs : (playback?.positionMs ?? 0);
  const durationMs = playback?.durationMs ?? 0;
  const displayedVol = isDraggingVol ? dragVol : (playback?.volumePercent ?? 50);

  const finishProgressDrag = (val: number) => {
    if (!isDraggingProgress) return;
    setIsDraggingProgress(false);
    send({ action: 'seek', positionMs: val });
  };

  const finishVolDrag = (val: number) => {
    if (!isDraggingVol) return;
    setIsDraggingVol(false);
    send({ action: 'volume', volumePercent: val });
  };

  const handleTest = async () => {
    if (!sourceForm.host.trim()) {
      setTestMsg('请先填写服务器 IP 或地址（无需填 http://）');
      return;
    }
    setBusy(true);
    setTestMsg('正在自动识别协议并测试连接...');
    const res = await testSourceConnection(sourceForm);
    setBusy(false);
    setTestMsg(res.success ? `✓ ${res.message}` : `✕ ${res.message}`);
  };

  const handleSave = async () => {
    if (!sourceForm.host.trim()) {
      setTestMsg('请先填写服务器 IP 或地址（无需填 http://）');
      return;
    }
    setBusy(true);
    setTestMsg('正在校验连接...');
    const check = await testSourceConnection(sourceForm);
    if (!check.success) {
      setBusy(false);
      setTestMsg(`✕ 连接未通过，未保存：${check.message}`);
      return;
    }
    setTestMsg('连接通过，正在保存并启动电视端扫描...');
    const ok = await saveSource(sourceForm);
    setBusy(false);
    if (ok) {
      setTestMsg(`✓ ${check.message}，已保存并开始索引`);
      setSourceForm({ ...sourceForm, host: '', password: '' });
      listSources().then(setSavedSources);
      showToast('已添加音源，电视正在扫描');
    } else {
      setTestMsg('✕ 保存失败，请重新扫码配对');
    }
  };

  const handleDeleteSource = async (id: string) => {
    if (confirmDeleteId !== id) {
      setConfirmDeleteId(id);
      return;
    }
    setConfirmDeleteId(null);
    const ok = await deleteSource(id);
    if (ok) {
      listSources().then(setSavedSources);
      showToast('已移除该音源');
    }
  };

  const handleLrcUpload = async (e: Event) => {
    const file = (e.target as HTMLInputElement).files?.[0];
    const trackId = playback?.currentTrack?.id;
    if (!file || !trackId) {
      showToast('请先在电视端播放一首曲目');
      return;
    }
    const ok = await uploadLyrics(trackId, await file.text());
    showToast(ok ? '歌词已同步至当前曲目' : '歌词上传失败');
  };

  const hostPlaceholder =
    sourceForm.type === 'SUBSONIC'
      ? '直接填 IP:端口，如 192.168.5.145:14533（无需 http://）'
      : sourceForm.type === 'WEBDAV'
        ? '直接填 IP:端口，如 192.168.5.10:5005（无需 http://）'
        : '填 NAS IP 或 smb://IP/共享名，如 192.168.5.10';

  const canShowCoverImg = isHttpCover(playback?.currentTrack?.coverUri) && !coverBroken;

  return (
    <div class="aura-app">
      <header class="aura-header" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', padding: '13px 16px', margin: '10px 14px 2px' }}>
        <div>
          <div style={{ display: 'flex', alignItems: 'center', gap: '8px' }}>
            <span style={{ width: '8px', height: '8px', borderRadius: '50%', background: 'var(--aura-gold)', boxShadow: '0 0 12px rgba(230,200,140,0.55)', flexShrink: 0 }} />
            <div style={{ fontSize: '17px', fontWeight: 650, letterSpacing: '0.2px' }}>LunaGlass · 露娜唱片</div>
          </div>
          <div style={{ fontSize: '12px', marginTop: '2px', color: authExpired ? '#ff8a8a' : connected ? '#7ee787' : 'rgba(255,255,255,0.58)' }}>
            {authExpired
              ? '✕ 配对码已失效，请重新扫描电视二维码'
              : connected
                ? '● 已连接客厅电视'
                : ipHint ? '电视 IP 可能已更换，请重新扫描电视上的二维码' : '○ 正在重连客厅电视...'}
          </div>
        </div>
        {savedSources.length === 0 && tab !== 'sources' && (
          <button onClick={() => setTab('sources')} style={{ ...pillBtn, background: 'rgba(230,200,140,0.16)', borderColor: 'rgba(230,200,140,0.45)', color: 'var(--aura-gold)' }}>
            + 添加曲库
          </button>
        )}
      </header>

      {scan?.isScanning && (
        <div
          style={{
            margin: '0 16px 12px',
            padding: '10px 14px',
            borderRadius: '14px',
            background: 'rgba(230,200,140,0.10)',
            border: '1px solid rgba(230,200,140,0.28)',
            fontSize: '12px',
            lineHeight: '18px',
            fontVariantNumeric: 'tabular-nums'
          }}
        >
          <div style={{ fontWeight: 600, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
            正在索引 {scan.sourceName} · 已发现 {scan.scannedCount} 首
          </div>
          <div style={{ opacity: 0.78, marginTop: '2px', height: '18px', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {scan.currentItem || '准备中...'}
          </div>
        </div>
      )}

      {tab === 'remote' && (
        <main style={{ padding: '8px 22px 16px', textAlign: 'center', maxWidth: '480px', margin: '0 auto' }}>
          {savedSources.length === 0 && !playback?.currentTrack && (
            <div
              onClick={() => setTab('sources')}
              class="aura-glass-soft"
              style={{ marginBottom: '16px', padding: '12px 16px', borderRadius: '16px', textAlign: 'left', cursor: 'pointer' }}
            >
              <div style={{ fontSize: '14px', fontWeight: 600 }}>尚未接入私有曲库</div>
              <div style={{ fontSize: '12px', opacity: 0.78, marginTop: '3px' }}>点此添加 Navidrome / WebDAV / SMB，无需填写 http:// →</div>
            </div>
          )}

          {/* Vinyl Disc / Cover */}
          <div style={{ width: '196px', height: '196px', margin: '10px auto 18px', borderRadius: '999px', background: 'radial-gradient(circle at 35% 30%, #252b38, #0d1017 72%)', border: '1px solid rgba(255,255,255,0.14)', boxShadow: '0 16px 40px rgba(0,0,0,0.55), inset 0 0 0 1px rgba(255,255,255,0.05), 0 0 42px rgba(230,200,140,0.08)', display: 'flex', alignItems: 'center', justifyContent: 'center', overflow: 'hidden', position: 'relative' }}>
            {canShowCoverImg ? (
              <img
                src={playback!.currentTrack!.coverUri!}
                alt=""
                onError={() => setCoverBroken(true)}
                style={{ width: '100%', height: '100%', objectFit: 'cover' }}
              />
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center' }}>
                <div style={{ width: '54px', height: '54px', borderRadius: '50%', background: 'rgba(230,200,140,0.12)', border: '1px solid rgba(230,200,140,0.35)', color: 'var(--aura-gold)', display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: '24px' }}>
                  ♪
                </div>
              </div>
            )}
          </div>

          <div style={{ fontSize: '20px', fontWeight: 650, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {playback?.currentTrack?.title || '等待电视起播'}
          </div>
          <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', gap: '8px', fontSize: '13px', marginTop: '7px', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {playback?.currentTrack ? (
              <>
                <span style={{ color: 'rgba(255,255,255,0.68)', overflow: 'hidden', textOverflow: 'ellipsis' }}>{playback.currentTrack.artist}</span>
                {playback.currentTrack.codec && (
                  <span class={isLosslessCodec(playback.currentTrack.codec) ? 'aura-badge aura-badge-gold' : 'aura-badge'}>
                    {playback.currentTrack.codec}
                  </span>
                )}
              </>
            ) : (
              <span style={{ color: 'rgba(255,255,255,0.68)' }}>可前往下方「曲库」选歌，或「音源」添加 NAS</span>
            )}
          </div>

          {/* Progress Scrubber */}
          <div style={{ marginTop: '22px' }}>
            <input
              type="range"
              class="aura-slider"
              min={0}
              max={Math.max(durationMs, 1)}
              value={displayedPosMs}
              onPointerDown={() => { setIsDraggingProgress(true); setDragPosMs(playback?.positionMs ?? 0); }}
              onTouchStart={() => { setIsDraggingProgress(true); setDragPosMs(playback?.positionMs ?? 0); }}
              onInput={(e) => setDragPosMs(Number((e.target as HTMLInputElement).value))}
              onChange={(e) => finishProgressDrag(Number((e.target as HTMLInputElement).value))}
              onPointerUp={(e) => finishProgressDrag(Number((e.target as HTMLInputElement).value))}
              onPointerCancel={() => setIsDraggingProgress(false)}
              onTouchEnd={(e) => finishProgressDrag(Number((e.target as HTMLInputElement).value))}
            />
            <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '12px', opacity: 0.62, marginTop: '2px', fontVariantNumeric: 'tabular-nums' }}>
              <span>{formatMs(displayedPosMs)}</span>
              <span>{formatMs(durationMs)}</span>
            </div>
          </div>

          {/* Primary Transport Controls (crisp vector SVGs, mathematically centered) */}
          <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', gap: '24px', marginTop: '20px' }}>
            <button onClick={() => send({ action: 'prev' })} style={transportBtn} aria-label="上一曲">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor" style={{ display: 'block' }}>
                <rect x="4" y="5" width="2.6" height="14" rx="1.3" />
                <path d="M19.2 5.9a1.2 1.2 0 0 0-1.85-1L8.4 10.98a1.2 1.2 0 0 0 0 2.04l8.95 6.08a1.2 1.2 0 0 0 1.85-1V5.9Z" />
              </svg>
            </button>
            <button onClick={() => send({ action: 'toggle' })} style={playBtn} aria-label={playback?.isPlaying ? '暂停' : '播放'}>
              {playback?.isPlaying ? (
                <svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor" style={{ display: 'block' }}>
                  <rect x="5.5" y="4.5" width="4.5" height="15" rx="1.8" />
                  <rect x="14" y="4.5" width="4.5" height="15" rx="1.8" />
                </svg>
              ) : (
                <svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor" style={{ display: 'block', transform: 'translateX(1.5px)' }}>
                  <path d="M7.2 4.9a1.3 1.3 0 0 1 1.98-1.1l11.2 7.1a1.3 1.3 0 0 1 0 2.2l-11.2 7.1a1.3 1.3 0 0 1-1.98-1.1V4.9Z" />
                </svg>
              )}
            </button>
            <button onClick={() => send({ action: 'next' })} style={transportBtn} aria-label="下一曲">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor" style={{ display: 'block' }}>
                <path d="M4.8 5.9a1.2 1.2 0 0 1 1.85-1l8.95 6.08a1.2 1.2 0 0 1 0 2.04l-8.95 6.08a1.2 1.2 0 0 1-1.85-1V5.9Z" />
                <rect x="17.4" y="5" width="2.6" height="14" rx="1.3" />
              </svg>
            </button>
          </div>

          {/* Volume & Immersive Card */}
          <div class="aura-glass" style={{ marginTop: '22px', padding: '14px 16px', borderRadius: '20px' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '13px', marginBottom: '6px' }}>
              <span style={{ opacity: 0.8 }}>电视音量</span>
              <span style={{ fontVariantNumeric: 'tabular-nums', fontWeight: 600 }}>{displayedVol}%</span>
            </div>
            <input
              type="range"
              class="aura-slider"
              min={0}
              max={100}
              value={displayedVol}
              onPointerDown={() => { setIsDraggingVol(true); setDragVol(playback?.volumePercent ?? 50); }}
              onTouchStart={() => { setIsDraggingVol(true); setDragVol(playback?.volumePercent ?? 50); }}
              onInput={(e) => {
                const v = Number((e.target as HTMLInputElement).value);
                setDragVol(v);
              }}
              onChange={(e) => finishVolDrag(Number((e.target as HTMLInputElement).value))}
              onPointerUp={(e) => finishVolDrag(Number((e.target as HTMLInputElement).value))}
              onPointerCancel={() => setIsDraggingVol(false)}
              onTouchEnd={(e) => finishVolDrag(Number((e.target as HTMLInputElement).value))}
            />
            <button
              onClick={() => send({ action: 'immersive' }, '已切换电视沉浸模式')}
              style={{ ...pillBtn, width: '100%', marginTop: '12px', padding: '11px 14px', fontSize: '14px', color: 'var(--aura-gold)', background: 'rgba(230,200,140,0.10)', borderColor: 'rgba(230,200,140,0.35)' }}
            >
              一键切换电视沉浸态
            </button>
          </div>
        </main>
      )}

      {tab === 'library' && (
        <main style={{ padding: '4px 16px 16px', maxWidth: '560px', margin: '0 auto' }}>
          <div style={{ display: 'flex', gap: 6, marginBottom: 14 }}>
            {(['albums', 'artists', 'folders', null] as const).map((key, i) =>
              <button key={i} aria-pressed={kind === key}
                style={{ ...pillBtn, flex: 1, padding: '10px 0', background: kind === key ? 'rgba(255,255,255,0.16)' : 'transparent', borderColor: kind === key ? 'rgba(255,255,255,0.28)' : 'rgba(255,255,255,0.10)' }}
                onClick={() => { setKind(key); setGroup(null); }}>
                {['专辑', '艺术家', '文件夹', '搜索'][i]}
              </button>)}
          </div>
          {kind ? <Browser key={JSON.stringify([kind, group, connected, scan?.isScanning])} kind={kind}
            group={group} select={setGroup} send={send} sources={savedSources} /> : <>
          <input
            type="search"
            placeholder="搜索歌名、歌手、专辑..."
            value={query}
            onInput={(e) => setQuery((e.target as HTMLInputElement).value)}
            style={inputStyle}
          />
          {loadingLib && <div style={{ textAlign: 'center', padding: '24px 0', opacity: 0.55, fontSize: '13px' }}>搜索曲库中...</div>}
          {!loadingLib && results.length === 0 && (
            <div style={{ textAlign: 'center', padding: '40px 16px', opacity: 0.65 }}>
              <div style={{ fontSize: '15px', fontWeight: 500 }}>没有找到匹配的曲目</div>
              <div style={{ fontSize: '12px', marginTop: '6px' }}>请更换关键词，或前往「音源」添加你的私有曲库</div>
            </div>
          )}
          {results.map((t) => (
            <div key={t.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '12px', padding: '12px 6px', borderBottom: '1px solid rgba(255,255,255,0.08)' }}>
              <div
                onClick={() => send({ action: 'playTrack', trackId: t.id }, `正在播放《${t.title}》`)}
                style={{ flex: 1, minWidth: 0, cursor: 'pointer' }}
              >
                <div style={{ fontSize: '15px', fontWeight: 500, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>{t.title}</div>
                <div style={{ fontSize: '12px', opacity: 0.72, marginTop: '3px', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                  {t.artist} · {t.album} · <span class={isLosslessCodec(t.codec) ? 'aura-inline-gold' : ''}>{t.codec}</span>
                </div>
              </div>
              <button
                onClick={() => send({ action: 'enqueueNext', trackId: t.id }, '已加入下一首播放')}
                style={{ ...pillBtn, padding: '7px 11px', fontSize: '12px', flexShrink: 0 }}
              >
                + 下一首
              </button>
            </div>
          ))}
          </>}
        </main>
      )}

      {tab === 'queue' && (
        <main style={{ padding: '4px 16px 16px', maxWidth: '560px', margin: '0 auto' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '12px' }}>
            <span style={{ fontSize: '14px', opacity: 0.78 }}>当前播放队列（{queueSize} 首）</span>
            <button
              disabled={queueSize === 0}
              onClick={() => send({ action: 'savePlaylist', playlistName: '客厅歌单' }, '已存为《客厅歌单》')}
              style={{ ...pillBtn, opacity: queueSize === 0 ? 0.45 : 1 }}
            >
              存为歌单
            </button>
          </div>
          {queueSize === 0 && (
            <div style={{ textAlign: 'center', padding: '40px 16px', opacity: 0.6, fontSize: '14px' }}>
              当前播放队列为空，去「曲库」点播一首吧
            </div>
          )}
          {queueRows}
        </main>
      )}

      {tab === 'sources' && (
        <main style={{ padding: '4px 16px 24px', maxWidth: '560px', margin: '0 auto' }}>
          {savedSources.length > 0 && (
            <div style={{ marginBottom: '20px' }}>
              <div style={{ fontSize: '13px', opacity: 0.68, marginBottom: '8px' }}>已接入音源（{savedSources.length}）</div>
              {savedSources.map((s) => (
                <div key={s.id} class="aura-glass-soft" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '10px', padding: '12px 14px', marginBottom: '8px', borderRadius: '16px' }}>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontSize: '14px', fontWeight: 550, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {s.name} · <span style={{ opacity: 0.72 }}>{s.trackCount} 首</span>
                    </div>
                    <div style={{ fontSize: '12px', opacity: 0.6, marginTop: '2px', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                      {s.type} · {s.host} · {s.isOnline ? '在线' : '离线'}
                    </div>
                  </div>
                  <button
                    onClick={() => handleDeleteSource(s.id)}
                    style={{
                      ...pillBtn,
                      padding: '6px 10px',
                      fontSize: '12px',
                      color: '#ff9b9b',
                      background: confirmDeleteId === s.id ? 'rgba(239,68,68,0.32)' : 'rgba(255,255,255,0.06)',
                      borderColor: confirmDeleteId === s.id ? 'rgba(239,68,68,0.65)' : 'rgba(255,255,255,0.12)'
                    }}
                  >
                    {confirmDeleteId === s.id ? '确认删除' : '删除'}
                  </button>
                </div>
              ))}
            </div>
          )}

          <div class="aura-glass" style={{ padding: '16px', borderRadius: '20px' }}>
            <div style={{ fontSize: '15px', fontWeight: 600, marginBottom: '4px' }}>添加私有曲库</div>
            <div style={{ fontSize: '12px', opacity: 0.65, marginBottom: '12px' }}>直接输入内网 IP 与端口即可，无需手打 http://</div>

            <div style={{ display: 'flex', gap: '8px', marginBottom: '12px' }}>
              {([
                ['SUBSONIC', 'Navidrome'],
                ['SMB', 'SMB 共享'],
                ['WEBDAV', 'WebDAV']
              ] as const).map(([type, label]) => (
                <button
                  key={type}
                  onClick={() => setSourceForm({ ...sourceForm, type })}
                  style={{
                    ...pillBtn,
                    flex: 1,
                    padding: '9px 6px',
                    background: sourceForm.type === type ? 'rgba(230,200,140,0.16)' : 'rgba(255,255,255,0.06)',
                    borderColor: sourceForm.type === type ? 'rgba(230,200,140,0.55)' : 'rgba(255,255,255,0.12)',
                    color: sourceForm.type === type ? 'var(--aura-gold)' : '#fff'
                  }}
                >
                  {label}
                </button>
              ))}
            </div>

            <input
              type="text"
              placeholder={hostPlaceholder}
              value={sourceForm.host}
              onInput={(e) => setSourceForm({ ...sourceForm, host: (e.target as HTMLInputElement).value })}
              style={inputStyle}
            />
            {sourceForm.type !== 'SUBSONIC' && (
              <input
                type="text"
                placeholder={sourceForm.type === 'SMB' ? '共享目录（如 music/FLAC）' : '根目录（如 /dav/music）'}
                value={sourceForm.shareOrRootPath}
                onInput={(e) => setSourceForm({ ...sourceForm, shareOrRootPath: (e.target as HTMLInputElement).value })}
                style={inputStyle}
              />
            )}
            <div style={{ display: 'flex', gap: '8px' }}>
              <input
                type="text"
                placeholder="用户名"
                value={sourceForm.username}
                onInput={(e) => setSourceForm({ ...sourceForm, username: (e.target as HTMLInputElement).value })}
                style={{ ...inputStyle, flex: 1 }}
              />
              <input
                type="password"
                placeholder="密码"
                value={sourceForm.password}
                onInput={(e) => setSourceForm({ ...sourceForm, password: (e.target as HTMLInputElement).value })}
                style={{ ...inputStyle, flex: 1 }}
              />
            </div>
            <input
              type="text"
              placeholder="音源名称（如：家里 Navidrome）"
              value={sourceForm.name}
              onInput={(e) => setSourceForm({ ...sourceForm, name: (e.target as HTMLInputElement).value })}
              style={inputStyle}
            />

            <div style={{ display: 'flex', gap: '10px', marginTop: '4px' }}>
              <button disabled={busy} onClick={handleTest} style={{ ...pillBtn, flex: 1, padding: '11px' }}>
                测试连接
              </button>
              <button disabled={busy} onClick={handleSave} style={{ ...pillBtn, flex: 1.3, padding: '11px', background: '#F7F8FB', borderColor: '#FFFFFF', color: '#090B10', fontWeight: 650, boxShadow: '0 10px 24px rgba(255,255,255,0.12)' }}>
                验证并保存扫描
              </button>
            </div>

            {testMsg && (
              <div style={{ marginTop: '12px', padding: '10px 12px', borderRadius: '12px', background: testMsg.startsWith('✕') ? 'rgba(239,68,68,0.18)' : 'rgba(34,197,94,0.18)', fontSize: '13px', lineHeight: 1.5 }}>
                {testMsg}
              </div>
            )}
          </div>

          <div class="aura-glass-soft" style={{ marginTop: '16px', padding: '14px 16px', borderRadius: '16px' }}>
            <div style={{ fontSize: '13px', opacity: 0.8, marginBottom: '8px' }}>上传 .lrc 歌词绑定当前播放曲目</div>
            <input type="file" accept=".lrc,.txt" onChange={handleLrcUpload} style={{ fontSize: '13px', width: '100%' }} />
          </div>
        </main>
      )}

      {toast && <div class="aura-toast">{toast}</div>}

      <nav class="aura-nav">
        {([
          ['remote', '遥控'],
          ['library', '浏览'],
          ['queue', '队列'],
          ['sources', '音源']
        ] as [Tab, string][]).map(([key, label]) => {
          const active = tab === key;
          return (
            <button
              key={key}
              onClick={() => setTab(key)}
              style={{
                flex: 1,
                background: active ? 'rgba(230,200,140,0.14)' : 'transparent',
                border: 'none',
                boxShadow: active ? 'inset 0 0 0 1px rgba(230,200,140,0.24)' : 'none',
                borderRadius: '12px',
                padding: '9px 0',
                margin: '0 3px',
                color: active ? '#E6C88C' : 'rgba(255,255,255,0.55)',
                fontSize: '14px',
                fontWeight: active ? 600 : 400
              }}
            >
              {label}
            </button>
          );
        })}
      </nav>
    </div>
  );
}

const pillBtn = {
  background: 'linear-gradient(180deg, rgba(255,255,255,0.14), rgba(255,255,255,0.05))',
  border: '1px solid rgba(255,255,255,0.14)',
  borderRadius: '12px',
  padding: '8px 14px',
  color: '#fff',
  fontSize: '13px',
  boxShadow: 'inset 0 1px 0 rgba(255,255,255,0.14)'
};

const transportBtn = {
  width: '52px',
  height: '52px',
  padding: 0,
  borderRadius: '999px',
  background: 'linear-gradient(180deg, rgba(255,255,255,0.11), rgba(255,255,255,0.035))',
  border: '1px solid rgba(255,255,255,0.14)',
  color: '#ffffff',
  boxShadow: 'inset 0 1px 0 rgba(255,255,255,0.16), 0 8px 20px rgba(0,0,0,0.30)',
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'center',
  lineHeight: 0,
  cursor: 'pointer'
};

const playBtn = {
  width: '68px',
  height: '68px',
  padding: 0,
  borderRadius: '999px',
  background: 'linear-gradient(180deg, #FFFFFF, #EDF0F5)',
  border: '1px solid rgba(255,255,255,0.65)',
  color: '#090B10',
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'center',
  lineHeight: 0,
  cursor: 'pointer',
  boxShadow: '0 12px 34px rgba(255,255,255,0.24), 0 0 0 1px rgba(255,255,255,0.28), 0 0 32px rgba(230,200,140,0.10)'
};

const iconActionBtn = {
  width: '32px',
  height: '32px',
  borderRadius: '10px',
  background: 'rgba(255,255,255,0.06)',
  border: '1px solid rgba(255,255,255,0.10)',
  color: '#fff',
  fontSize: '14px',
  flexShrink: 0
};

const inputStyle = {
  width: '100%',
  padding: '11px 14px',
  marginBottom: '10px',
  borderRadius: '14px',
  border: '1px solid rgba(255,255,255,0.14)',
  background: 'linear-gradient(180deg, rgba(255,255,255,0.08), rgba(255,255,255,0.035))',
  boxShadow: 'inset 0 1px 0 rgba(255,255,255,0.10)',
  color: '#fff',
  fontSize: '16px',
  boxSizing: 'border-box' as const
};

function Browser({ kind, group, select, send, sources }: {
  kind: BrowseKind;
  group: BrowseGroup | null;
  select: (group: BrowseGroup | null) => void;
  send: (command: Record<string, unknown>, message: string) => void;
  sources: SavedSource[];
}) {
  const [rows, setRows] = useState<(BrowseTrack | BrowseGroup)[] | null>(null);
  const [error, setError] = useState(false);
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    setError(false);
    browseLibrary(kind, group, controller.signal).then(data => {
      if (!controller.signal.aborted) setRows(data);
    }).catch(() => { if (!controller.signal.aborted) setError(true); });
    return () => controller.abort();
  }, [kind, group, retry]);

  const tracks = rows?.filter((row): row is BrowseTrack => 'id' in row) ?? [];
  const rowStyle = { display: 'flex', alignItems: 'center', gap: 10, width: '100%', padding: '14px 4px',
    color: 'inherit', background: 'none', border: 0, borderBottom: '1px solid #ffffff18' };
  const titleStyle = { flex: 1, minWidth: 0, textAlign: 'left', overflowWrap: 'anywhere' } as const;
  return <>
    {group && <div style={{ marginBottom: 12 }}>
      <button style={pillBtn} onClick={() => select(null)}>‹ 返回</button>
      <h3 style={{ overflowWrap: 'anywhere' }}>{group.name || '未命名'}</h3>
      {tracks.length > 0 && <div style={{ display: 'flex', gap: 8 }}>
        <button style={{ ...pillBtn, background: '#F7F8FB', borderColor: '#FFFFFF', color: '#090B10', fontWeight: 650 }}
          onClick={() => send(groupCommand(tracks, false), '开始播放')}>
          ▶ {kind === 'albums' ? '整张播放' : '全部播放'} · {tracks.length} 首
        </button>
        <button style={pillBtn} onClick={() => send(groupCommand(tracks, true), '已加入下一首')}>
          + {kind === 'albums' ? '整张插队' : '全部插队'}
        </button>
      </div>}
    </div>}
    {error ? <button style={pillBtn} onClick={() => setRetry(retry + 1)}>读取失败，点击重试</button>
      : !rows ? <p>正在读取曲库…</p> : !rows.length ? <p>暂无曲目，请在「音源」中添加或扫描曲库。</p>
      : rows.map(row => 'id' in row ?
        <div key={row.id} style={rowStyle}>
          <button style={{ ...titleStyle, background: 'none', color: 'inherit', border: 0 }}
            onClick={() => send({ action: 'playTrack', trackId: row.id }, '正在播放')}>
            {row.title}<br/><small style={{ opacity: 0.65 }}>{row.artist} · {formatMs(row.durationMs)}</small>
          </button>
          <button style={pillBtn} onClick={() => send({ action: 'enqueueNext', trackId: row.id }, '已插队')}>+ 下一首</button>
        </div> :
        <button key={JSON.stringify(row)} style={rowStyle} onClick={() => select(row)}>
          <span style={titleStyle}>{row.name || '未命名'}
            {row.sourceId && <small style={{ display: 'block', opacity: 0.6 }}>
              {sources.find(s => s.id === row.sourceId)?.name}
            </small>}
          </span>
          <span style={{ opacity: 0.65 }}>{row.count} 首　›</span>
        </button>)}
  </>;
}
