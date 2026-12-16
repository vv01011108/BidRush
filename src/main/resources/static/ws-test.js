const logEl = document.getElementById('log');
const connBadge = document.getElementById('connBadge');
const createBtn = document.getElementById('createBtn');
const connectBtn = document.getElementById('connectBtn');
const disconnectBtn = document.getElementById('disconnectBtn');
const bidBtn = document.getElementById('bidBtn');
const clearLogBtn = document.getElementById('clearLogBtn');
const auctionIdInput = document.getElementById('auctionIdInput');
const amountInput = document.getElementById('amountInput');

let client = null;
let currentEndTime = null;

function nowLabel() {
    return new Date().toTimeString().slice(0, 8);
}

function appendLog(line) {
    logEl.textContent += `[${nowLabel()}] ${line}\n`;
    logEl.scrollTop = logEl.scrollHeight;
}

function setBadge(text, stateClass) {
    connBadge.textContent = text;
    connBadge.className = stateClass ? `badge ${stateClass}` : 'badge';
}

function parseLocalDateTime(value) {
    if (!value) return null;
    const match = String(value).match(
        /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?/
    );
    if (!match) return null;
    const [, y, m, d, hh, mm, ss, frac = ''] = match;
    const ms = Number((frac + '000').slice(0, 3));
    return new Date(Number(y), Number(m) - 1, Number(d), Number(hh), Number(mm), Number(ss), ms);
}

function renderAuction(data, source) {
    document.getElementById('sourceLabel').textContent = source;
    document.getElementById('mId').textContent = data.id ?? '-';
    document.getElementById('mPrice').textContent =
        typeof data.currentPrice === 'number' ? `${data.currentPrice.toLocaleString()}원` : '-';
    document.getElementById('mBidder').textContent = data.highestBidder ?? 'null';
    document.getElementById('mStatus').textContent = data.status ?? '-';
    document.getElementById('mEndTime').textContent = data.endTime ?? '-';
    currentEndTime = parseLocalDateTime(data.endTime);
    // 이미 종료된 경매(초기 GET 조회 등)면 입찰 버튼 비활성화, 아니면 다시 활성화
    bidBtn.disabled = data.status === 'CLOSED';

    if (typeof data.currentPrice === 'number') {
        amountInput.value = String(data.currentPrice + 1000);
    }
    updateRemaining();
}

function renderClosed(closed) {
    document.getElementById('sourceLabel').textContent = '경매 종료 알림';
    document.getElementById('mStatus').textContent = 'CLOSED';
    document.getElementById('mPrice').textContent =
        typeof closed.finalPrice === 'number' ? `${closed.finalPrice.toLocaleString()}원` : '-';
    document.getElementById('mBidder').textContent = closed.winner ?? '(유찰)';
    document.getElementById('mEndTime').textContent = closed.endTime ?? '-';

    currentEndTime = null; // 남은 시간 카운트다운 정지
    updateRemaining();
    document.getElementById('mRemain').textContent = '종료';
    bidBtn.disabled = true;

    setBadge(`AUCTION CLOSED (id=${closed.auctionId})`, 'closed');
}

function updateRemaining() {
    const el = document.getElementById('mRemain');
    if (!currentEndTime) {
        if (el.textContent === '종료') return; // 종료 알림을 받은 뒤에는 표시 유지
        el.textContent = '-';
        el.className = 'v';
        return;
    }
    const diffMs = currentEndTime.getTime() - Date.now();
    if (diffMs <= 0) {
        el.textContent = '0.0초 (마감 경과)';
        el.className = 'v';
    } else if (diffMs <= 5000) {
        el.textContent = `${(diffMs / 1000).toFixed(1)}초 (5초 이내)`;
        el.className = 'v extend-active';
    } else {
        el.textContent = `${(diffMs / 1000).toFixed(1)}초`;
        el.className = 'v';
    }
}

setInterval(updateRemaining, 100);

async function fetchInitialAuction(id) {
    const res = await fetch(`/api/auctions/${id}`);
    const text = await res.text();
    if (!res.ok) {
        appendLog(`GET /api/auctions/${id} 실패 (${res.status}): ${text}`);
        return;
    }
    const data = JSON.parse(text);
    renderAuction(data, '초기 GET 조회');
    appendLog(`GET /api/auctions/${id} 응답: ${text}`);
}

createBtn.addEventListener('click', async () => {
    const payload = {
        title: document.getElementById('titleInput').value.trim() || '웹소켓 테스트 경매',
        startPrice: Number(document.getElementById('startPriceInput').value),
        durationSeconds: Number(document.getElementById('durationInput').value),
    };
    try {
        const res = await fetch('/api/auctions', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload),
        });
        const text = await res.text();
        appendLog(`POST /api/auctions (${res.status}): ${text}`);
        if (res.ok) {
            const data = JSON.parse(text);
            auctionIdInput.value = String(data.id);
            renderAuction(data, '경매 생성 응답');
        }
    } catch (err) {
        appendLog(`경매 생성 요청 오류: ${err.message}`);
    }
});

connectBtn.addEventListener('click', async () => {
    const id = auctionIdInput.value.trim();
    if (!id) {
        appendLog('경매 ID를 먼저 입력하거나 경매를 생성하세요.');
        return;
    }
    if (typeof window.StompJs === 'undefined') {
        appendLog('StompJs 스크립트를 불러오지 못했습니다. CDN 네트워크 연결을 확인하세요.');
        return;
    }

    if (client) {
        await client.deactivate();
        client = null;
    }

    await fetchInitialAuction(id);

    const destination = `/topic/auctions/${id}`;
    const closedDestination = `/topic/auctions/${id}/closed`;
    client = new StompJs.Client({
        brokerURL: 'ws://localhost:8080/ws',
        reconnectDelay: 0,
        debug: (str) => {
            appendLog(`STOMP DEBUG | ${str.trim()}`);
        },
        onConnect: () => {
            setBadge(`CONNECTED (${destination})`, 'connected');
            disconnectBtn.disabled = false;
            client.subscribe(destination, (message) => {
                appendLog(`MESSAGE 수신 (${destination}): ${message.body}`);
                const updated = JSON.parse(message.body);
                renderAuction(updated, `STOMP MESSAGE (${destination})`);
            });
            // 경매 종료 알림은 별도 토픽으로 수신
            client.subscribe(closedDestination, (message) => {
                appendLog(`🔔 경매 종료 수신 (${closedDestination}): ${message.body}`);
                renderClosed(JSON.parse(message.body));
            });
        },
        onStompError: (frame) => {
            setBadge('STOMP ERROR', 'error');
            appendLog(`STOMP ERROR: ${frame.headers['message'] || ''} ${frame.body || ''}`);
        },
        onWebSocketError: () => {
            setBadge('WS ERROR', 'error');
            appendLog('WebSocket 연결 오류가 발생했습니다.');
        },
        onWebSocketClose: (event) => {
            setBadge('DISCONNECTED', '');
            disconnectBtn.disabled = true;
            appendLog(`WebSocket 종료 (code=${event.code})`);
        },
    });

    appendLog('ws://localhost:8080/ws 연결 시작 (client.activate())');
    client.activate();
});

disconnectBtn.addEventListener('click', async () => {
    if (client) {
        await client.deactivate();
        client = null;
    }
});

bidBtn.addEventListener('click', async () => {
    const id = auctionIdInput.value.trim();
    if (!id) {
        appendLog('입찰할 경매 ID를 입력하세요.');
        return;
    }
    const payload = {
        bidder: document.getElementById('bidderInput').value.trim() || 'ws-tester',
        amount: Number(amountInput.value),
    };
    try {
        const res = await fetch(`/api/auctions/${id}/bids`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload),
        });
        const text = await res.text();
        appendLog(`POST /api/auctions/${id}/bids (${res.status}): ${text}`);
    } catch (err) {
        appendLog(`입찰 요청 오류: ${err.message}`);
    }
});

clearLogBtn.addEventListener('click', () => {
    logEl.textContent = '';
});