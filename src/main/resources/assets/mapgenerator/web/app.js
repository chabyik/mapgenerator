'use strict';

(() => {
	const $ = (id) => document.getElementById(id);
	const canvas = $('map');
	const ctx = canvas.getContext('2d');

	const REGION = 512;
	const MAX_LOD = 3;
	const MIN_SCALE = 1 / 32;
	const MAX_SCALE = 16;
	const TILE_REFETCH_MS = 500;
	const COVERAGE_REFETCH_MS = 1000;

	const ERRORS = {
		not_in_world: '먼저 월드에 접속하세요.',
		bad_radius: '반경은 1 이상 100,000 이하로 입력하세요.',
		out_of_world: '영역이 월드 경계를 벗어납니다.',
		no_area: '먼저 영역을 설정하세요.',
		incomplete: '아직 영역 안의 모든 청크가 수집되지 않았습니다.',
		export_running: '이미 내보내기가 진행 중입니다.',
		timeout: '게임이 제때 응답하지 않았습니다. 다시 시도하세요.',
		forbidden: '요청이 거부되었습니다.',
		bad_request: '입력값을 확인하세요.',
		internal: '오류가 발생했습니다. 게임 로그를 확인하세요.',
	};

	const fmt = (n) => Number(n).toLocaleString('ko-KR');
	const floorDiv = (a, b) => Math.floor(a / b);

	// ---- state ----------------------------------------------------------------------------------------------

	let sseUp = false;
	let everConnected = false;
	let state = null;
	let areaKey = null;
	let worldKey = null;
	let player = null;
	let exportJob = null;
	const view = { x: 0, z: 0, scale: 1 };
	let viewInitialized = false;
	const tileVersions = new Map(); // "rx,rz" -> latest version from the server
	const tiles = new Map(); // "rx,rz,lod" -> { img, v, missing, loading, lastFetch }
	let coverageImg = null;
	let coverageDirty = true;
	let coverageFetching = false;
	let lastCoverageFetch = 0;
	let drawQueued = false;
	let retryTimer = null;

	// ---- drawing --------------------------------------------------------------------------------------------

	function requestDraw() {
		if (!drawQueued) {
			drawQueued = true;
			requestAnimationFrame(draw);
		}
	}

	function scheduleRetry(ms) {
		if (!retryTimer) {
			retryTimer = setTimeout(() => {
				retryTimer = null;
				requestDraw();
			}, ms);
		}
	}

	function cssSize() {
		const r = canvas.getBoundingClientRect();
		return { w: r.width, h: r.height };
	}

	function resize() {
		const dpr = window.devicePixelRatio || 1;
		const { w, h } = cssSize();
		canvas.width = Math.max(1, Math.round(w * dpr));
		canvas.height = Math.max(1, Math.round(h * dpr));
		requestDraw();
	}

	function toScreen(wx, wz) {
		const { w, h } = cssSize();
		return [(wx - view.x) * view.scale + w / 2, (wz - view.z) * view.scale + h / 2];
	}

	function toWorld(sx, sy) {
		const { w, h } = cssSize();
		return [(sx - w / 2) / view.scale + view.x, (sy - h / 2) / view.scale + view.z];
	}

	function lodFor(scale) {
		const dpr = window.devicePixelRatio || 1;
		return Math.max(0, Math.min(MAX_LOD, Math.floor(-Math.log2(scale * dpr) + 1e-9)));
	}

	function draw() {
		drawQueued = false;
		const dpr = window.devicePixelRatio || 1;
		const { w, h } = cssSize();
		ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
		ctx.fillStyle = '#0f1114';
		ctx.fillRect(0, 0, w, h);
		updateEmptyMessage();
		updateZoomLabel();

		const area = state && state.area;
		if (!area) {
			drawPlayer();
			return;
		}

		const [ax0, az0] = toScreen(area.minX, area.minZ);
		const [ax1, az1] = toScreen(area.maxX + 1, area.maxZ + 1);
		ctx.fillStyle = '#191c21';
		ctx.fillRect(ax0, az0, ax1 - ax0, az1 - az0);

		const [wx0, wz0] = toWorld(0, 0);
		const [wx1, wz1] = toWorld(w, h);
		const rx0 = Math.max(area.minChunkX >> 5, floorDiv(wx0, REGION));
		const rx1 = Math.min(area.maxChunkX >> 5, floorDiv(wx1, REGION));
		const rz0 = Math.max(area.minChunkZ >> 5, floorDiv(wz0, REGION));
		const rz1 = Math.min(area.maxChunkZ >> 5, floorDiv(wz1, REGION));
		const lod = lodFor(view.scale);
		const visible = new Set();

		ctx.save();
		ctx.beginPath();
		ctx.rect(ax0, az0, ax1 - ax0, az1 - az0);
		ctx.clip();
		ctx.imageSmoothingEnabled = view.scale * dpr < 1;
		for (let rz = rz0; rz <= rz1; rz++) {
			for (let rx = rx0; rx <= rx1; rx++) {
				drawTile(rx, rz, lod, visible);
			}
		}
		ctx.imageSmoothingEnabled = false;
		if ($('optMissing').checked) {
			drawCoverage(area);
		}
		if ($('optGrid').checked && view.scale >= 2) {
			drawChunkGrid(wx0, wz0, wx1, wz1);
		}
		drawNearestMissing();
		ctx.restore();

		ctx.strokeStyle = '#4f9dff';
		ctx.lineWidth = 1.5;
		ctx.strokeRect(ax0, az0, ax1 - ax0, az1 - az0);

		drawPlayer();
		pruneTiles(visible);
	}

	function drawTile(rx, rz, lod, visible) {
		const regionKey = rx + ',' + rz;
		const tileKey = regionKey + ',' + lod;
		visible.add(tileKey);
		const latest = tileVersions.get(regionKey) || 0;
		let t = tiles.get(tileKey);
		if (!t) {
			t = { img: null, v: -1, missing: false, loading: false, lastFetch: 0 };
			tiles.set(tileKey, t);
		}
		const stale = t.v < 0 || t.v < latest;
		if (stale && !t.loading) {
			const wait = t.lastFetch + TILE_REFETCH_MS - performance.now();
			if (wait <= 0) {
				fetchTile(rx, rz, lod, t, latest);
			} else {
				scheduleRetry(wait);
			}
		}
		let img = t.img;
		if (!img) {
			for (let other = 0; other <= MAX_LOD && !img; other++) {
				const alt = tiles.get(regionKey + ',' + other);
				if (alt && alt.img) {
					img = alt.img;
				}
			}
		}
		if (img) {
			drawSnapped(img, rx * REGION, rz * REGION, (rx + 1) * REGION, (rz + 1) * REGION);
		}
	}

	/** Draws an image over a world rectangle with edges snapped to device pixels, so adjacent tiles leave no seams. */
	function drawSnapped(img, wx0, wz0, wx1, wz1) {
		const dpr = window.devicePixelRatio || 1;
		const snap = (v) => Math.round(v * dpr) / dpr;
		const [sx0, sy0] = toScreen(wx0, wz0);
		const [sx1, sy1] = toScreen(wx1, wz1);
		const x0 = snap(sx0);
		const y0 = snap(sy0);
		ctx.drawImage(img, x0, y0, snap(sx1) - x0, snap(sy1) - y0);
	}

	function fetchTile(rx, rz, lod, t, version) {
		t.loading = true;
		t.lastFetch = performance.now();
		fetch(`/api/tile/${rx}/${rz}.png?lod=${lod}&v=${version}`, { cache: 'no-store' })
			.then((res) => {
				if (res.status === 404) {
					return null;
				}
				if (!res.ok) {
					throw new Error('HTTP ' + res.status);
				}
				return res.blob().then((b) => createImageBitmap(b));
			})
			.then((bitmap) => {
				if (bitmap) {
					if (t.img && t.img.close) {
						t.img.close();
					}
					t.img = bitmap;
					t.missing = false;
				} else {
					t.missing = true;
				}
				t.v = version;
			})
			.catch(() => {
				// keep the old image; retry after the throttle window
			})
			.finally(() => {
				t.loading = false;
				requestDraw();
			});
	}

	function pruneTiles(visible) {
		if (tiles.size <= 600) {
			return;
		}
		for (const [k, t] of tiles) {
			if (tiles.size <= 400) {
				break;
			}
			if (!visible.has(k) && !t.loading) {
				if (t.img && t.img.close) {
					t.img.close();
				}
				tiles.delete(k);
			}
		}
	}

	function drawCoverage(area) {
		const now = performance.now();
		if (coverageDirty && !coverageFetching) {
			const wait = lastCoverageFetch + COVERAGE_REFETCH_MS - now;
			if (wait <= 0) {
				fetchCoverage();
			} else {
				scheduleRetry(wait);
			}
		}
		if (!coverageImg) {
			return;
		}
		drawSnapped(coverageImg, area.minChunkX * 16, area.minChunkZ * 16, (area.maxChunkX + 1) * 16, (area.maxChunkZ + 1) * 16);
	}

	function fetchCoverage() {
		coverageFetching = true;
		coverageDirty = false;
		lastCoverageFetch = performance.now();
		const forArea = areaKey;
		fetch('/api/coverage.png', { cache: 'no-store' })
			.then((res) => (res.ok ? res.blob().then((b) => createImageBitmap(b)) : null))
			.then((bitmap) => {
				if (forArea !== areaKey) {
					return;
				}
				if (coverageImg && coverageImg.close) {
					coverageImg.close();
				}
				coverageImg = bitmap;
			})
			.catch(() => {
				coverageDirty = true;
			})
			.finally(() => {
				coverageFetching = false;
				requestDraw();
			});
	}

	function drawChunkGrid(wx0, wz0, wx1, wz1) {
		ctx.strokeStyle = 'rgba(255, 255, 255, 0.08)';
		ctx.lineWidth = 1;
		ctx.beginPath();
		for (let x = Math.floor(wx0 / 16) * 16; x <= wx1; x += 16) {
			const [sx] = toScreen(x, 0);
			ctx.moveTo(Math.round(sx) + 0.5, 0);
			ctx.lineTo(Math.round(sx) + 0.5, canvas.height);
		}
		for (let z = Math.floor(wz0 / 16) * 16; z <= wz1; z += 16) {
			const [, sy] = toScreen(0, z);
			ctx.moveTo(0, Math.round(sy) + 0.5);
			ctx.lineTo(canvas.width, Math.round(sy) + 0.5);
		}
		ctx.stroke();
	}

	function drawNearestMissing() {
		const p = state && state.progress;
		if (!p || !p.nearestMissing || p.complete) {
			return;
		}
		const [cx, cz] = p.nearestMissing;
		const [sx, sy] = toScreen(cx * 16, cz * 16);
		const size = Math.max(16 * view.scale, 6);
		ctx.strokeStyle = '#f5b84a';
		ctx.lineWidth = 2;
		ctx.strokeRect(sx, sy, size, size);
	}

	function drawPlayer() {
		if (!player) {
			return;
		}
		const area = state && state.area;
		if (area && player.dimension !== area.dimension) {
			return;
		}
		const [sx, sy] = toScreen(player.x, player.z);
		const yaw = (player.yaw * Math.PI) / 180;
		const dx = -Math.sin(yaw);
		const dz = Math.cos(yaw);
		ctx.save();
		ctx.translate(sx, sy);
		ctx.rotate(Math.atan2(dz, dx));
		ctx.beginPath();
		ctx.moveTo(11, 0);
		ctx.lineTo(-7, 7);
		ctx.lineTo(-3, 0);
		ctx.lineTo(-7, -7);
		ctx.closePath();
		ctx.fillStyle = '#ffffff';
		ctx.strokeStyle = '#0f1114';
		ctx.lineWidth = 2;
		ctx.stroke();
		ctx.fill();
		ctx.restore();
	}

	function updateEmptyMessage() {
		const el = $('mapEmpty');
		let text = '';
		if (!sseUp) {
			text = everConnected ? '게임과의 연결이 끊어졌습니다. 다시 연결하는 중…' : '게임에 연결하는 중…';
		} else if (!state || !state.connected) {
			text = '월드에 접속하면 지도가 표시됩니다.';
		} else if (!state.area) {
			text = '영역을 설정하세요. 게임에서 /mapgen area <반경> 을 입력하거나 오른쪽 패널을 사용하세요.';
		}
		el.textContent = text;
		el.hidden = !text;
	}

	function updateZoomLabel() {
		const s = view.scale;
		$('zoomLevel').textContent = s >= 1 ? `1블록 = ${+s.toFixed(2)}px` : `1px = ${+(1 / s).toFixed(2)}블록`;
	}

	// ---- view controls --------------------------------------------------------------------------------------

	function setScale(scale, anchorX, anchorY) {
		const clamped = Math.min(MAX_SCALE, Math.max(MIN_SCALE, scale));
		if (anchorX === undefined) {
			view.scale = clamped;
		} else {
			const [wx, wz] = toWorld(anchorX, anchorY);
			view.scale = clamped;
			const [nx, nz] = toWorld(anchorX, anchorY);
			view.x += wx - nx;
			view.z += wz - nz;
		}
		requestDraw();
	}

	function fitArea() {
		const area = state && state.area;
		if (!area) {
			return;
		}
		const { w, h } = cssSize();
		view.x = area.centerX + 0.5;
		view.z = area.centerZ + 0.5;
		setScale((Math.min(w, h) * 0.9) / area.size);
	}

	function gotoPlayer() {
		if (player) {
			view.x = player.x;
			view.z = player.z;
			requestDraw();
		}
	}

	let drag = null;
	canvas.addEventListener('pointerdown', (e) => {
		canvas.setPointerCapture(e.pointerId);
		drag = { x: e.clientX, y: e.clientY, vx: view.x, vz: view.z, moved: false };
		canvas.classList.add('dragging');
	});
	canvas.addEventListener('pointermove', (e) => {
		const r = canvas.getBoundingClientRect();
		const [wx, wz] = toWorld(e.clientX - r.left, e.clientY - r.top);
		$('cursorPos').textContent = `X ${fmt(Math.floor(wx))}, Z ${fmt(Math.floor(wz))}`;
		if (drag) {
			const dx = e.clientX - drag.x;
			const dy = e.clientY - drag.y;
			if (Math.abs(dx) + Math.abs(dy) > 3 && !drag.moved) {
				drag.moved = true;
				$('optFollow').checked = false;
			}
			view.x = drag.vx - dx / view.scale;
			view.z = drag.vz - dy / view.scale;
			requestDraw();
		}
	});
	const endDrag = () => {
		drag = null;
		canvas.classList.remove('dragging');
	};
	canvas.addEventListener('pointerup', endDrag);
	canvas.addEventListener('pointercancel', endDrag);
	canvas.addEventListener('pointerleave', () => {
		$('cursorPos').textContent = '—';
	});
	canvas.addEventListener('wheel', (e) => {
		e.preventDefault();
		const r = canvas.getBoundingClientRect();
		setScale(view.scale * Math.exp(-e.deltaY * 0.0015), e.clientX - r.left, e.clientY - r.top);
	}, { passive: false });
	canvas.addEventListener('dblclick', (e) => {
		const r = canvas.getBoundingClientRect();
		setScale(view.scale * 2, e.clientX - r.left, e.clientY - r.top);
	});
	$('zoomIn').addEventListener('click', () => setScale(view.scale * 1.5));
	$('zoomOut').addEventListener('click', () => setScale(view.scale / 1.5));
	$('fitArea').addEventListener('click', fitArea);
	$('gotoPlayer').addEventListener('click', gotoPlayer);
	for (const id of ['optMissing', 'optGrid']) {
		$(id).addEventListener('change', requestDraw);
	}
	$('optFollow').addEventListener('change', () => {
		if ($('optFollow').checked) {
			gotoPlayer();
		}
	});

	// ---- panel ----------------------------------------------------------------------------------------------

	function updateConnection() {
		const badge = $('connBadge');
		if (!sseUp) {
			badge.dataset.state = 'offline';
			badge.textContent = '게임 연결 끊김';
		} else if (state && state.connected) {
			badge.dataset.state = 'online';
			badge.textContent = '월드 접속 중';
		} else {
			badge.dataset.state = 'idle';
			badge.textContent = '월드 미접속';
		}
	}

	function updateWorld() {
		const world = state && state.world;
		$('worldLabel').textContent = world ? `${world.label} (${world.singleplayer ? '싱글플레이' : '멀티플레이'})` : '—';
		$('worldDim').textContent = (player && player.dimension) || (state && state.area && state.area.dimension) || '—';
		$('playerPos').textContent = player ? `X ${fmt(Math.floor(player.x))}, Z ${fmt(Math.floor(player.z))}` : '—';
		const cx = $('centerX');
		const cz = $('centerZ');
		cx.placeholder = player ? `현재 ${Math.floor(player.x)}` : '';
		cz.placeholder = player ? `현재 ${Math.floor(player.z)}` : '';
		updateAreaPreview();
	}

	function updateProgress() {
		const p = state && state.progress;
		const area = state && state.area;
		const fill = $('progressFill');
		const hint = $('nearestHint');
		if (!area || !p) {
			fill.style.width = '0';
			fill.classList.remove('done');
			$('progressPct').textContent = '—';
			$('progressCount').textContent = area ? '' : '영역 없음';
			hint.textContent = '';
			return;
		}
		if (!p.ready) {
			$('progressPct').textContent = '계산 중…';
			$('progressCount').textContent = '';
			hint.textContent = '';
			return;
		}
		const pct = p.total ? (p.loaded / p.total) * 100 : 0;
		fill.style.width = pct.toFixed(2) + '%';
		fill.classList.toggle('done', p.complete);
		$('progressBar').setAttribute('aria-valuenow', pct.toFixed(1));
		$('progressPct').textContent = p.complete ? '100% 완료' : pct.toFixed(1) + '%';
		$('progressCount').textContent = `${fmt(p.loaded)} / ${fmt(p.total)} 청크`;
		if (p.complete) {
			hint.textContent = '모든 청크를 수집했습니다. 이제 내보낼 수 있습니다.';
		} else if (p.nearestMissing) {
			const [cx, cz] = p.nearestMissing;
			hint.textContent = `가장 가까운 미수집 청크: X ${fmt(cx * 16 + 8)}, Z ${fmt(cz * 16 + 8)} 부근`;
		} else if (player && player.dimension !== area.dimension) {
			hint.textContent = `영역은 ${area.dimension} 차원에 있습니다.`;
		} else {
			hint.textContent = '';
		}
	}

	function updateAreaInfo() {
		const area = state && state.area;
		const el = $('currentArea');
		if (!area) {
			el.textContent = '';
			return;
		}
		el.textContent = `현재 영역: 기준점 (${fmt(area.centerX)}, ${fmt(area.centerZ)}), 반경 ${fmt(area.radius)} → `
			+ `(${fmt(area.minX)}, ${fmt(area.minZ)}) ~ (${fmt(area.maxX)}, ${fmt(area.maxZ)}), `
			+ `${fmt(area.size)}×${fmt(area.size)}px, ${area.dimension}`;
		if (!$('radius').value) {
			$('radius').value = area.radius;
			updateAreaPreview();
		}
	}

	function readInt(id) {
		const raw = $(id).value.trim();
		if (raw === '') {
			return null;
		}
		const n = Number(raw);
		return Number.isInteger(n) ? n : NaN;
	}

	function updateAreaPreview() {
		const preview = $('areaPreview');
		const r = readInt('radius');
		let cx = readInt('centerX');
		let cz = readInt('centerZ');
		if (r === null || Number.isNaN(r) || r < 1) {
			preview.textContent = '기준점을 비워두면 플레이어의 현재 위치를 사용합니다.';
			return;
		}
		if (Number.isNaN(cx) || Number.isNaN(cz)) {
			preview.textContent = '좌표는 정수로 입력하세요.';
			return;
		}
		const usesPlayer = cx === null || cz === null;
		if (cx === null) {
			cx = player ? Math.floor(player.x) : null;
		}
		if (cz === null) {
			cz = player ? Math.floor(player.z) : null;
		}
		if (cx === null || cz === null) {
			preview.textContent = '기준점을 입력하거나 월드에 접속하세요.';
			return;
		}
		const chunks = (floorDiv(cx + r, 16) - floorDiv(cx - r, 16) + 1) * (floorDiv(cz + r, 16) - floorDiv(cz - r, 16) + 1);
		preview.textContent = `(${fmt(cx - r)}, ${fmt(cz - r)}) ~ (${fmt(cx + r)}, ${fmt(cz + r)}), `
			+ `${fmt(2 * r + 1)}×${fmt(2 * r + 1)}px, ${fmt(chunks)} 청크`
			+ (usesPlayer ? ' (플레이어 위치 기준)' : '');
	}

	function updateExport() {
		const p = state && state.progress;
		const running = exportJob && exportJob.state === 'running';
		const ready = !!(state && state.connected && state.area && p && p.complete);
		$('exportBtn').disabled = !ready || running;
		$('exportHint').textContent = ready
			? `${fmt(state.area.size)}×${fmt(state.area.size)}px PNG로 저장합니다.`
			: '영역 안의 모든 청크를 수집하면 PNG로 내보낼 수 있습니다.';
		const bar = $('exportProgress');
		const msg = $('exportMessage');
		if (!exportJob) {
			bar.hidden = true;
			return;
		}
		bar.hidden = exportJob.state !== 'running';
		$('exportFill').style.width = (exportJob.progress * 100).toFixed(1) + '%';
		msg.className = 'message';
		msg.replaceChildren();
		if (exportJob.state === 'running') {
			msg.textContent = `내보내는 중… ${(exportJob.progress * 100).toFixed(0)}%`;
		} else if (exportJob.state === 'done') {
			msg.classList.add('ok');
			const link = document.createElement('a');
			link.href = `/api/export/${exportJob.id}/file`;
			link.download = exportJob.fileName;
			link.textContent = '다운로드';
			const path = document.createElement('span');
			path.className = 'path';
			path.textContent = exportJob.file;
			msg.append('내보내기 완료. ', link, path);
		} else if (exportJob.state === 'failed') {
			msg.classList.add('error');
			msg.textContent = '내보내기 실패: ' + (exportJob.error || '알 수 없는 오류');
		}
	}

	function setMessage(id, text, kind) {
		const el = $(id);
		el.className = 'message' + (kind ? ' ' + kind : '');
		el.textContent = text;
	}

	async function api(method, path, body) {
		const res = await fetch(path, {
			method,
			headers: body !== undefined ? { 'Content-Type': 'application/json' } : {},
			body: body !== undefined ? JSON.stringify(body) : undefined,
		});
		let data = null;
		try {
			data = await res.json();
		} catch (e) {
			// non-JSON body
		}
		if (!res.ok) {
			const code = data && data.error;
			throw new Error(ERRORS[code] || (data && data.message) || '요청에 실패했습니다.');
		}
		return data;
	}

	$('useMyPos').addEventListener('click', () => {
		if (player) {
			$('centerX').value = Math.floor(player.x);
			$('centerZ').value = Math.floor(player.z);
			updateAreaPreview();
		}
	});
	for (const id of ['centerX', 'centerZ', 'radius']) {
		$(id).addEventListener('input', updateAreaPreview);
	}

	$('areaForm').addEventListener('submit', async (e) => {
		e.preventDefault();
		const radius = readInt('radius');
		const centerX = readInt('centerX');
		const centerZ = readInt('centerZ');
		if (radius === null || Number.isNaN(radius) || radius < 1 || radius > 100000) {
			setMessage('areaMessage', ERRORS.bad_radius, 'error');
			return;
		}
		if (Number.isNaN(centerX) || Number.isNaN(centerZ)) {
			setMessage('areaMessage', '좌표는 정수로 입력하세요.', 'error');
			return;
		}
		$('applyArea').disabled = true;
		try {
			const next = await api('POST', '/api/area', { radius, centerX, centerZ });
			applyState(next);
			setMessage('areaMessage', '영역을 설정했습니다.', 'ok');
		} catch (err) {
			setMessage('areaMessage', err.message, 'error');
		} finally {
			$('applyArea').disabled = false;
		}
	});

	$('clearArea').addEventListener('click', async () => {
		if (!state || !state.area || !confirm('영역을 해제할까요? 수집한 데이터는 유지됩니다.')) {
			return;
		}
		try {
			applyState(await api('DELETE', '/api/area'));
			setMessage('areaMessage', '영역을 해제했습니다.', 'ok');
		} catch (err) {
			setMessage('areaMessage', err.message, 'error');
		}
	});

	$('exportBtn').addEventListener('click', async () => {
		$('exportBtn').disabled = true;
		setMessage('exportMessage', '내보내기를 시작하는 중…');
		try {
			await api('POST', '/api/export', {});
		} catch (err) {
			setMessage('exportMessage', err.message, 'error');
			updateExport();
		}
	});

	// ---- server events --------------------------------------------------------------------------------------

	function areaIdentity(s) {
		const a = s && s.area;
		return a ? [a.dimension, a.minX, a.minZ, a.maxX, a.maxZ].join('|') : null;
	}

	function resetMapData() {
		for (const t of tiles.values()) {
			if (t.img && t.img.close) {
				t.img.close();
			}
		}
		tiles.clear();
		tileVersions.clear();
		if (coverageImg && coverageImg.close) {
			coverageImg.close();
		}
		coverageImg = null;
		coverageDirty = true;
	}

	function applyState(next) {
		const nextWorld = next.world ? next.world.id : null;
		const nextArea = areaIdentity(next);
		const worldChanged = nextWorld !== worldKey;
		const areaChanged = nextArea !== areaKey;
		state = next;
		if (worldChanged || areaChanged) {
			worldKey = nextWorld;
			areaKey = nextArea;
			resetMapData();
		}
		coverageDirty = true;
		if (next.player) {
			player = next.player;
		} else if (!next.connected) {
			player = null;
		}
		if (next.export) {
			exportJob = next.export;
		}
		if (next.area && (areaChanged || !viewInitialized)) {
			fitArea();
			viewInitialized = true;
		} else if (!viewInitialized && player) {
			gotoPlayer();
			viewInitialized = true;
		}
		updateConnection();
		updateWorld();
		updateProgress();
		updateAreaInfo();
		updateExport();
		requestDraw();
	}

	function applyUpdate(data) {
		for (const [rx, rz, v] of data.tiles) {
			tileVersions.set(rx + ',' + rz, v);
		}
		if (state && data.progress) {
			state.progress = data.progress;
			updateProgress();
			updateExport();
		}
		coverageDirty = true;
		requestDraw();
	}

	function applyPlayer(p) {
		player = p;
		if (state) {
			state.player = p;
		}
		if ($('optFollow').checked) {
			view.x = p.x;
			view.z = p.z;
		}
		updateWorld();
		requestDraw();
	}

	function applyExport(job) {
		exportJob = job;
		updateExport();
	}

	function connect() {
		const es = new EventSource('/api/events');
		es.addEventListener('state', (e) => applyState(JSON.parse(e.data)));
		es.addEventListener('update', (e) => applyUpdate(JSON.parse(e.data)));
		es.addEventListener('player', (e) => applyPlayer(JSON.parse(e.data)));
		es.addEventListener('export', (e) => applyExport(JSON.parse(e.data)));
		es.addEventListener('open', () => {
			if (everConnected) {
				// we may have missed updates while disconnected: refetch everything visible
				for (const t of tiles.values()) {
					t.v = -1;
				}
				coverageDirty = true;
			}
			sseUp = true;
			everConnected = true;
			updateConnection();
			requestDraw();
		});
		es.addEventListener('error', () => {
			sseUp = false;
			updateConnection();
			requestDraw();
		});
	}

	new ResizeObserver(resize).observe(canvas);
	resize();
	updateConnection();
	connect();
})();
