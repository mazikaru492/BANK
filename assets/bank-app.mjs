    import { companies, companyById, createMarket, advanceMarket, upgradeMarket, quantityForBudget, emptyPortfolio, validPortfolio, validMarket, reservedCash, reservedShares, bookFor, limitsFor, feeFor, placeOrder, settleOrders, cancelOrder, simulationTime } from './stocks.mjs';
    import { registerDemoAccount, listDemoAccounts, authenticateDemoAccount, demoStorageKey, deleteDemoAccount, legacyDemoDeleted } from './demo-accounts.mjs';
    (() => {
      let PIN = "9314";
      let balance = 0;
      let loggedIn = false;
      let afterLoginRoute = "balance";
      let databaseMode = false;
      let apiReady = false;
      let account = null;
      let transactionPending = false;
      let sessionVersion = 0;
      let activeDemoAccount = null, registrationComplete = false;

      // 金額を日本円の表示形式に整える。
      const formatYen = (amount) => `${amount.toLocaleString("ja-JP")} 円`;

      const api = async (action, input) => {
        let response;
        try {
          // PC Bの配信サーバー経由でPC Aへ転送し、Cookieを同一Originで扱う。
          response = await fetch("/api/bank?action=" + encodeURIComponent(action), {
            method: input === undefined ? "GET" : "POST",
            credentials: "include",
            cache: "no-store",
            headers: input === undefined ? {} : { "Content-Type": "application/json" },
            body: input === undefined ? undefined : JSON.stringify(input)
          });
        } catch { throw new Error("接続できません。操作を送信した場合は、残高・取引履歴で結果を確認してください。"); }
        const data = await response.json().catch(() => { throw new Error("応答を確認できません。サーバーの状態と取引結果を確認してください。"); });
        if (!response.ok) throw new Error(data.error || "操作に失敗しました。");
        return data;
      };
      const applyAccount = value => {
        document.querySelector('#account-deleted-status').hidden = true;
        account = value; balance = value.balance;
        document.querySelector("#account-bank").textContent = value.bankCode;
        document.querySelector("#account-branch").textContent = value.branchCode;
        document.querySelector("#account-number").textContent = value.accountNumber;
        document.querySelector("#balance-value").textContent = formatYen(balance);
      };
      const refreshHistory = async () => {
        const section = document.querySelector("#transaction-history");
        const error = document.querySelector("#history-error");
        const container = document.querySelector("#history-rows");
        const accountId = account?.id;
        section.hidden = false; error.hidden = true;
        try {
          const data = await api("history");
          if (account?.id !== accountId) return;
          container.replaceChildren();
          data.history.forEach(item => {
            const row = document.createElement("p");
            row.className = "receipt-amount";
            row.textContent = `${item.date}　${item.kind}　${formatYen(item.amount)} / 残高 ${formatYen(item.balance)}`;
            container.append(row);
          });
          if (!data.history.length) container.textContent = "お取引はまだありません。";
        } catch {
          if (account?.id !== accountId) return;
          error.textContent = "取引履歴を取得できませんでした。残高照会で再度お試しください。"; error.hidden = false;
        }
      };


      const receiptDialog = document.querySelector("#receipt-dialog");
      const receiptLaunch = document.querySelector("#receipt-launch");
      const receiptDetails = document.querySelector("#receipt-details");
      let receiptSequence = 0;
      const showReceipt = (kind, amount, before, destination = null, saved = null) => {
        const timestamp = new Intl.DateTimeFormat("ja-JP", {
          timeZone: "Asia/Tokyo", year: "numeric", month: "2-digit", day: "2-digit",
          hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23"
        }).format(saved?.date ? new Date(saved.date) : new Date());
        const rows = [
          ["取引区分", kind],
          ["取引日時", timestamp + "（日本時間）"],
          [saved?.id ? "取引番号" : "サンプル番号", saved?.id || "SAMPLE-" + String(++receiptSequence).padStart(4, "0")],
          ["口座", account ? `まなび銀行 / 支店${account.branchCode} / ${account.accountNumber}` : "まなび銀行 / 支店024 / ****256"]
        ];
        if (destination) {
          rows.push(["振込先銀行コード", destination.bankCode],
            ["振込先支店コード", destination.branchCode],
            ["振込先口座番号", destination.accountNumber],
            ["振込先名義", destination.recipientName]);
        }
        if (kind !== "残高照会") rows.push(["取引前残高", formatYen(before)]);
        rows.push(["取引後残高", formatYen(balance)]);
        receiptDetails.replaceChildren();
        rows.forEach(([label, value]) => {
          const row = document.createElement("div");
          row.className = "receipt-row";
          const term = document.createElement("dt");
          const definition = document.createElement("dd");
          term.textContent = label;
          definition.textContent = value;
          row.append(term, definition);
          receiptDetails.append(row);
        });
        document.querySelector("#receipt-title").textContent = kind + "レシート";
        document.querySelector("#receipt-amount-label").textContent = kind === "残高照会" ? "現在の残高" : "取引金額";
        document.querySelector("#receipt-amount").textContent = formatYen(amount);
        receiptLaunch.hidden = false;
        receiptDialog.showModal();
      };
      receiptLaunch.addEventListener("click", () => receiptDialog.showModal());
      document.querySelector("#receipt-close").addEventListener("click", () => receiptDialog.close());
      document.querySelector("#receipt-print").addEventListener("click", () => window.print());

      // 操作結果を対象パネルに表示し、前回の表示種別を置き換える。
      const showNotice = (element, message, type) => {
        element.textContent = message;
        element.className = `notice ${type}`;
      };

      // 1円以上の安全な整数だけを取引金額として受け付ける。
      const isValidAmount = (value) => Number.isSafeInteger(value) && value >= 1;

      const pendingTransactions = new Map();
      const transactionRequest = async (kind, input) => {
        const details = [account.id, kind, input.amount];
        if (kind === "transfer") {
          details.push(input.bankCode, input.branchCode, input.accountNumber,
            input.recipientName.normalize("NFKC").replace(/\s/gu, ""));
        }
        // Save only a fingerprint and request ID in the browser, never the PIN.
        const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(details)));
        const key = "manabi-transaction:" + Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, "0")).join("");
        let requestId = pendingTransactions.get(key);
        try { requestId ??= sessionStorage.getItem(key); } catch { /* Retry in this page. */ }
        requestId ??= crypto.randomUUID();
        pendingTransactions.set(key, requestId);
        try { sessionStorage.setItem(key, requestId); } catch { /* Retry in this page. */ }
        return { key, requestId };
      };

      const performTransaction = async (kind, input, form) => {
        if (transactionPending) return;
        transactionPending = true;
        const controls = [...document.querySelectorAll("#practice button[type=submit], #logout-button")];
        controls.forEach(button => button.disabled = true);
        const notice = document.querySelector("#" + kind + "-notice");
        if (kind === "balance") document.querySelector("#balance-result").hidden = true;
        try {
          showNotice(notice, "処理中です。", "");
          const transaction = kind === "balance" ? null : await transactionRequest(kind, input);
          const data = await api(kind, transaction ? { ...input, requestId: transaction.requestId } : input);
          if (transaction) {
            pendingTransactions.delete(transaction.key);
            try { sessionStorage.removeItem(transaction.key); } catch { /* Storage can be unavailable. */ }
          }
          applyAccount(data.account);
          if (kind === "balance") document.querySelector("#balance-result").hidden = false;
          showNotice(notice, `${data.receipt.kind}が完了しました。現在の残高: ${formatYen(balance)}`, "success");
          const receipt = data.receipt;
          showReceipt(receipt.kind, receipt.amount, receipt.before, receipt.destination, receipt);
          form.reset();
          await refreshHistory();
          if (kind === "withdraw") await refreshWithdrawal();
        } catch (error) { showNotice(notice, error.message, "error"); }
        finally { controls.forEach(button => button.disabled = false); transactionPending = false; }
      };



      const todayJapan = () => new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Tokyo", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
      const emptyDemo = () => ({ balance: 0, limit: null, used: 0, date: todayJapan(), quantity: 0, cost: 0, entries: [], price: 1000, prices: [1000], stockMarket: null, portfolio: emptyPortfolio() });
      let demo = emptyDemo();
      let withdrawal = null;
      let withdrawalRequest = 0;
      let market = null;
      let holding = { quantity: 0, cost: 0 };
      let stockMarket = null, portfolio = emptyPortfolio(), selectedStock = '7203', legacy = { quantity: 0, cost: 0, price: 1000 };
      let cardEntries = [];
      let chartPaused = false;
      let marketLoading = false;
      let marketRequest = 0;
      let statementRequest = 0;
      let background = { kind: "default", color: "#edf3ee", image: "" };
      let backgroundDraft = { ...background };
      let imageLoading = false;
      let imageRequest = 0;
      const demoKey = () => activeDemoAccount ? demoStorageKey(activeDemoAccount.id) : "manabi-demo-v2";
      const resetDemoDay = () => {
        if (demo.date !== todayJapan()) { demo.date = todayJapan(); demo.used = 0; }
      };
      const loadDemo = () => {
        try {
          const saved = localStorage.getItem(demoKey());
          const value = saved ? JSON.parse(saved) : emptyDemo();
          if (![value.balance, value.used, value.quantity, value.cost, value.price].every(number => Number.isSafeInteger(number) && number >= 0)
            || value.price < 1 || value.price > 1000000 || (value.limit !== null && (!Number.isSafeInteger(value.limit) || value.limit < 0))
            || !Array.isArray(value.entries) || !Array.isArray(value.prices) || !value.prices.length
            || !value.entries.every(entry => entry && ["virtual-card", "physical-card"].includes(entry.cardType)
              && typeof entry.date === "string" && /^\d{4}-\d{2}-\d{2}$/.test(entry.date)
              && typeof entry.merchant === "string" && entry.merchant.length <= 100
              && Number.isSafeInteger(entry.amount) && entry.amount > 0 && entry.sample === false)
            || !value.prices.every(price => Number.isSafeInteger(price) && price >= 1 && price <= 1000000)) throw new Error();
          const upgradedMarket = value.stockMarket ? upgradeMarket(value.stockMarket) : null;
          if ((value.portfolio && !validPortfolio(value.portfolio)) || (upgradedMarket && !validMarket(upgradedMarket))) throw new Error();
          demo = value; resetDemoDay(); balance = demo.balance;
          portfolio = value.portfolio || emptyPortfolio(); stockMarket = upgradedMarket;
          demo.stockMarket = upgradedMarket; demo.portfolio = portfolio;
          holding = { quantity: demo.quantity, cost: demo.cost };
          market = { price: demo.price, prices: demo.prices.slice(-40), updatedAt: Date.now() };
          cardEntries = demo.entries;
          document.querySelector("#balance-value").textContent = formatYen(balance);
          return true;
        } catch {
          const error = document.querySelector("#login-error");
          error.textContent = "デモデータを読み込めません。このブラウザの保存設定を確認してください。";
          return false;
        }
      };
      const commitDemo = (patch, notice) => {
        if (!demoAccountExists()) { showNotice(notice, 'この口座は退会済みです。', 'error'); return false; }
        resetDemoDay();
        const next = { ...demo, ...patch, price: market?.price || demo.price, prices: market?.prices || demo.prices };
        try { localStorage.setItem(demoKey(), JSON.stringify(next)); }
        catch { showNotice(notice, "保存できませんでした。ブラウザの保存容量・設定を確認してください。", "error"); return false; }
        demo = next; balance = next.balance;
        holding = { quantity: next.quantity, cost: next.cost }; cardEntries = next.entries;
        portfolio = next.portfolio || emptyPortfolio(); stockMarket = next.stockMarket || null;
        document.querySelector("#balance-value").textContent = formatYen(balance);
        return true;
      };
      const renderWithdrawal = (fill = false) => {
        if (!withdrawal) return;
        const text = `1日の上限: ${withdrawal.limit === null ? "なし" : formatYen(withdrawal.limit)} / 今日の出金: ${formatYen(withdrawal.used)}${withdrawal.remaining === null ? "" : " / 残り: " + formatYen(withdrawal.remaining)}（日本時間）`;
        document.querySelector("#withdraw-limit-summary").textContent = text;
        document.querySelector("#settings-limit-summary").textContent = text;
        if (fill) document.querySelector("#withdrawal-limit").value = withdrawal.limit ?? "";
      };
      const refreshWithdrawal = async (fill = false) => {
        const version = sessionVersion, request = ++withdrawalRequest;
        try {
          let value;
          if (databaseMode) value = (await api("settings")).settings;
          else { resetDemoDay(); value = { limit: demo.limit, used: demo.used, date: demo.date, remaining: demo.limit === null ? null : Math.max(0, demo.limit - demo.used) }; }
          if (!loggedIn || version !== sessionVersion || request !== withdrawalRequest) return;
          withdrawal = value; renderWithdrawal(fill);
        } catch (error) {
          if (version !== sessionVersion || !loggedIn || request !== withdrawalRequest) return;
          document.querySelector("#withdraw-limit-summary").textContent = "上限情報を取得できませんでした。";
          showNotice(document.querySelector("#settings-notice"), error.message, "error");
        }
      };
      const featureAction = async (notice, operation) => {
        if (transactionPending || !loggedIn) return;
        transactionPending = true;
        const buttons = [...document.querySelectorAll("#practice button[type=submit], #logout-button")];
        buttons.forEach(button => button.disabled = true);
        try { await operation(); }
        catch (error) { showNotice(notice, error.message, "error"); }
        finally { transactionPending = false; buttons.forEach(button => button.disabled = false); if (stockMarket) renderInvestmentTotal(); }
      };
      document.querySelector("#limit-form").addEventListener("submit", event => {
        event.preventDefault();
        const raw = document.querySelector("#withdrawal-limit").value.trim();
        const limit = raw === "" ? null : Number(raw), pin = document.querySelector("#limit-pin").value;
        const notice = document.querySelector("#settings-notice");
        if (document.querySelector("#withdrawal-limit").validity.badInput || (limit !== null && (!Number.isSafeInteger(limit) || limit < 0))) return showNotice(notice, "上限額は0円以上の整数で入力してください。", "error");
        featureAction(notice, async () => {
          if (databaseMode) { withdrawal = (await api("settings", { limit, pin })).settings; withdrawalRequest++; }
          else {
            if (pin !== PIN) throw new Error("暗証番号が違います。");
            if (!commitDemo({ limit }, notice)) return;
            await refreshWithdrawal();
          }
          renderWithdrawal(true); document.querySelector("#limit-pin").value = "";
          showNotice(notice, "1日の引き出し上限を保存しました。", "success");
        });
      });
      const stockNotice = () => document.querySelector('#investment-notice');
      const stockCellRow = (body, values) => {
        const row = document.createElement('tr');
        values.forEach(value => { const cell = document.createElement('td'); if (value instanceof Node) cell.append(value); else cell.textContent = value; row.append(cell); });
        body.append(row); return row;
      };
      const signedYen = value => (value > 0 ? '+' : '') + formatYen(value);
      const stockChoice = document.querySelector('#stock-symbol');
      let stockListPage = 1, stockListSignature = '';
      const stockPageSize = 8;
      const normalizeStockSearch = value => String(value).normalize('NFKC').toLocaleLowerCase().replace(/[ぁ-ゖ]/g, c => String.fromCharCode(c.charCodeAt(0) + 0x60));
      companies.forEach(c => { const option = document.createElement('option'); option.value = c.id; option.textContent = `${c.id} ${c.name} / ${c.sector}`; stockChoice.append(option); });
      [...new Set(companies.map(c => c.sector))].forEach(sector => { const option = document.createElement('option'); option.value = sector; option.textContent = sector; document.querySelector('#stock-sector').append(option); });
      const renderStockList = () => {
        const body = document.querySelector('#stock-watch-rows');
        const terms = document.querySelector('#stock-search').value.trim().split(/\s+/).filter(Boolean).map(normalizeStockSearch);
        const sector = document.querySelector('#stock-sector').value, scope = document.querySelector('#stock-scope').value;
        const available = Math.max(0, balance - reservedCash(portfolio));
        const matches = companies.filter(c => {
          const text = normalizeStockSearch([c.id,c.name,c.sector,c.business,...(c.searchTerms || [])].join(' '));
          if (!terms.every(term => text.includes(term)) || sector !== 'all' && c.sector !== sector) return false;
          if (scope === 'held') return (portfolio.holdings[c.id]?.quantity || 0) > 0;
          if (scope === 'affordable') { const ask = stockMarket && bookFor(stockMarket.quotes[c.id]).ask; return ask !== null && ask > 0 && ask + feeFor(ask) <= available; }
          return true;
        });
        const sort = document.querySelector('#stock-sort').value;
        matches.sort((a,b) => {
          if (sort === 'name') return a.name.localeCompare(b.name,'ja');
          if (sort === 'price' && stockMarket) return stockMarket.quotes[a.id].price-stockMarket.quotes[b.id].price || a.id.localeCompare(b.id);
          if (sort === 'change' && stockMarket) { const qa=stockMarket.quotes[a.id],qb=stockMarket.quotes[b.id]; return qb.price/qb.previousClose-qa.price/qa.previousClose || a.id.localeCompare(b.id); }
          return a.id.localeCompare(b.id);
        });
        const pages = Math.max(1,Math.ceil(matches.length/stockPageSize)); stockListPage = Math.max(1,Math.min(stockListPage,pages));
        const start=(stockListPage-1)*stockPageSize, page=matches.slice(start,start+stockPageSize);
        document.querySelector('#stock-count').textContent=`企業一覧：${matches.length}社 / 全${companies.length}社`;
        document.querySelector('#stock-page-range').textContent=matches.length?`${start+1}〜${start+page.length}件を表示`:'条件に合う会社がありません。';
        document.querySelector('#stock-page-status').textContent=`${stockListPage} / ${pages}ページ`;
        document.querySelector('#stock-page-prev').disabled=stockListPage===1; document.querySelector('#stock-page-next').disabled=stockListPage===pages;
        const signature=page.map(c=>c.id).join(',');
        if(signature!==stockListSignature || !body.children.length) {
          stockListSignature=signature;body.replaceChildren();
          for(const c of page) {
            const card=document.createElement('article');card.className='stock-company-card';card.dataset.company=c.id;
            const title=document.createElement('h4');title.textContent=c.name;
            const meta=document.createElement('p');meta.textContent=`${c.id} ｜ ${c.sector}`;
            const business=document.createElement('p');business.className='stock-card-business';business.textContent=c.business;
            const price=document.createElement('div');price.className='stock-card-price';const amount=document.createElement('strong'),change=document.createElement('span');price.append(amount,change);
            const button=document.createElement('button');button.type='button';button.className='secondary-button';button.dataset.symbol=c.id;button.textContent='詳細を見る・投資する';button.setAttribute('aria-label',`${c.id} ${c.name}の詳細と投資`);
            card.append(title,meta,business,price,button);body.append(card);
          }
          if(!page.length) {const p=document.createElement('p');p.className='field-help';p.textContent='検索語や分野を変更すると、別の会社を探せます。';body.append(p);}
        }
        for(const card of body.querySelectorAll('[data-company]')) {
          const id=card.dataset.company,q=stockMarket?.quotes[id],change=q?q.price-q.previousClose:0;
          card.classList.toggle('is-selected',id===selectedStock);
          const button=card.querySelector('button');button.setAttribute('aria-pressed',String(id===selectedStock));
          card.querySelector('strong').textContent=q?formatYen(q.price):'読み込み中';
          const diff=card.querySelector('.stock-card-price span');diff.textContent=q?`前日比 ${change>0?'+':''}${(change/q.previousClose*100).toFixed(2)}%`:'架空株価';diff.className=change>=0?'stock-up':'stock-down';
        }
      };
      const svgItem = (parent, tag, attributes) => { const node = document.createElementNS('http://www.w3.org/2000/svg', tag); Object.entries(attributes).forEach(([key,value]) => node.setAttribute(key, String(value))); parent.append(node); };
      const renderStockChart = quote => {
        const all = quote.candles, candles = all.slice(-Number(document.querySelector('#chart-range').value));
        const low = Math.max(0, Math.min(...candles.map(c => c.low)) - 2), high = Math.max(...candles.map(c => c.high)) + 2;
        const y = price => 195 - (price - low) * 170 / (high - low), width = 520 / candles.length;
        const bars = document.querySelector('#chart-candles'), volumes = document.querySelector('#chart-volume'); bars.replaceChildren(); volumes.replaceChildren();
        const maxVolume = Math.max(1, ...candles.map(c => c.volume)), average = [];
        candles.forEach((c,i) => {
          const x = 60 + width * (i + .5), color = c.close >= c.open ? '#b53030' : '#2469a6';
          svgItem(bars, 'line', { x1:x, x2:x, y1:y(c.high), y2:y(c.low), stroke:color, 'stroke-width':1 });
          svgItem(bars, 'rect', { x:x-width*.3, y:Math.min(y(c.open),y(c.close)), width:Math.max(1,width*.6), height:Math.max(1,Math.abs(y(c.open)-y(c.close))), fill:color });
          const h = c.volume / maxVolume * 35; svgItem(volumes, 'rect', { x:x-width*.3, y:245-h, width:Math.max(1,width*.6), height:h, fill:color, opacity:.55 });
          const index = all.length - candles.length + i;
          if (index >= 9) average.push(`${x},${y(all.slice(index-9,index+1).reduce((s,b) => s+b.close,0)/10)}`);
        });
        document.querySelector('#chart-line').setAttribute('points', average.join(' '));
        document.querySelector('#chart-high').textContent = high.toLocaleString('ja-JP'); document.querySelector('#chart-low').textContent = low.toLocaleString('ja-JP');
        document.querySelector('#chart-title').textContent = `${companyById(selectedStock).name}の架空株価・ローソク足`;
        document.querySelector('#chart-description').textContent = `直近${candles.length}本のローソク足。現在${quote.price}円、期間安値${low}円、高値${high}円。下段は架空出来高。`;
      };
      const renderInvestment = () => {
        const company = companyById(selectedStock); stockChoice.value = selectedStock;
        document.querySelector('#stock-name').textContent = `${company.id} ${company.name} / ${company.sector}`;
        for (const key of ['business','strength','risk']) document.querySelector('#stock-'+key).textContent = company[key];
        document.querySelector('#stock-source').href = company.source;
        document.querySelector('#stock-trade-title').textContent = `${company.name}に投資する`;
        renderStockList();
        if (!stockMarket) return;
        const q = stockMarket.quotes[selectedStock], book = bookFor(q), h = portfolio.holdings[selectedStock] || { quantity:0, cost:0 };
        const change = q.price - q.previousClose, value = h.quantity * q.price, profit = value - h.cost;
        document.querySelector('#investment-price').textContent = formatYen(q.price);
        const changeNode = document.querySelector('#stock-change'); changeNode.textContent = `前日比 ${signedYen(change)} / ${(change / q.previousClose * 100).toFixed(2)}%`; changeNode.className = change >= 0 ? 'stock-up' : 'stock-down';
        document.querySelector('#investment-balance').textContent = formatYen(balance);
        document.querySelector('#stock-available').textContent = `買付可能 ${formatYen(Math.max(0,balance-reservedCash(portfolio)))}（拘束 ${formatYen(reservedCash(portfolio))}）`;
        document.querySelector('#stock-funding').hidden = balance - reservedCash(portfolio) > 0;
        document.querySelector('#stock-selected-cost').textContent = book.ask === null ? '売気配がありません' : `1株 約${formatYen(book.ask+feeFor(book.ask))}`;
        document.querySelector('#holding-quantity').textContent = h.quantity.toLocaleString('ja-JP') + ' 株';
        document.querySelector('#stock-sellable').textContent = `売却可能 ${h.quantity-reservedShares(portfolio,selectedStock)} 株`;
        document.querySelector('#holding-value').textContent = formatYen(value); document.querySelector('#holding-profit').textContent = `取得原価 ${formatYen(h.cost)} / 評価損益 ${signedYen(profit)}`;
        const metrics = document.querySelector('#stock-metrics'); metrics.replaceChildren(); const limits = limitsFor(q);
        const limitInput = document.querySelector('#stock-limit'); limitInput.min = limits.low; limitInput.max = limits.high; if (!limitInput.value) limitInput.value = q.price;
        [['前日終値',formatYen(q.previousClose)],['始値',formatYen(q.open)],['高値 / 安値',`${formatYen(q.high)} / ${formatYen(q.low)}`],['出来高',q.volume.toLocaleString('ja-JP')+' 株'],['値幅制限',`${limits.low.toLocaleString('ja-JP')}〜${limits.high.toLocaleString('ja-JP')} 円`],['状態',q.price === limits.high ? 'ストップ高' : q.price === limits.low ? 'ストップ安' : '取引中（架空）']].forEach(([title,text])=>{ const div=document.createElement('div'),dt=document.createElement('dt'),dd=document.createElement('dd');dt.textContent=title;dd.textContent=text;div.append(dt,dd);metrics.append(div); });
        renderStockChart(q); document.querySelector('#chart-updated').textContent = `${simulationTime(stockMarket)} ｜ 約3秒 = 練習1分${chartPaused ? ' ｜ 一時停止中' : ''}`;
        const board = document.querySelector('#stock-book'); board.replaceChildren();
        for (let i=0;i<5;i++) stockCellRow(board,[book.asks[i].price === null ? '—' : book.asks[i].quantity.toLocaleString('ja-JP'),book.asks[i].price === null ? '売気配なし' : formatYen(book.asks[i].price),book.bids[i].price === null ? '買気配なし' : formatYen(book.bids[i].price),book.bids[i].price === null ? '—' : book.bids[i].quantity.toLocaleString('ja-JP')]);
        const news = document.querySelector('#stock-news'); news.replaceChildren(); stockMarket.news.slice(0,3).forEach(item=>{const p=document.createElement('p'); p.className='field-help';p.textContent=`${simulationTime(item)} ${item.text}`;news.append(p);});
        const holdingsBody = document.querySelector('#stock-holdings'); holdingsBody.replaceChildren(); let totalValue=0,totalCost=0;
        Object.entries(portfolio.holdings).filter(([,item])=>item.quantity>0).forEach(([id,item])=>{const v=item.quantity*stockMarket.quotes[id].price;totalValue+=v;totalCost+=item.cost;const sell=document.createElement('button');sell.type='button';sell.className='secondary-button';sell.dataset.holding=id;sell.textContent='売却へ';sell.setAttribute('aria-label',`${companyById(id).name}の保有株を売却`);sell.disabled=item.quantity-reservedShares(portfolio,id)<=0;stockCellRow(holdingsBody,[`${id} ${companyById(id).name}`,`${item.quantity} 株`,formatYen(Math.round(item.cost/item.quantity)),formatYen(v),signedYen(v-item.cost),sell]);});
        if (!holdingsBody.children.length) stockCellRow(holdingsBody,['保有株はありません。','','','','','']);
        document.querySelector('#stock-portfolio-total').textContent=`株式評価額 ${formatYen(totalValue)} / 評価損益 ${signedYen(totalValue-totalCost)} / 実現損益 ${signedYen(portfolio.realized)}（手数料込み・税引前）`;
        document.querySelector('#stock-total-assets').textContent=formatYen(balance+totalValue+legacy.quantity*legacy.price);
        const overallProfit=portfolio.realized+totalValue-totalCost,overall=document.querySelector('#stock-overall-profit');overall.textContent=signedYen(overallProfit);overall.className=overallProfit>=0?'stock-up':'stock-down';
        document.querySelector('#stock-realized-profit').textContent=`売却済 ${signedYen(portfolio.realized)} / 保有分 ${signedYen(totalValue-totalCost)}`;
        const ordersBody = document.querySelector('#stock-orders'); ordersBody.replaceChildren(); const statuses={open:'未約定',filled:'約定',cancelled:'取消',expired:'失効'};
        [...portfolio.orders].reverse().slice(0,50).forEach(order=>{const control=document.createElement('span');if(order.status==='open'){const button=document.createElement('button');button.type='button';button.className='secondary-button';button.dataset.cancel=order.id;button.textContent='取消';button.setAttribute('aria-label',`${order.symbol} ${order.side==='buy'?'買い':'売り'} ${order.quantity}株の注文を取消`);control.append(button);}stockCellRow(ordersBody,[`${order.symbol} ${companyById(order.symbol).name} / ${order.side==='buy'?'買':'売'}`,`${order.quantity} 株`,order.type==='market'?'成行':formatYen(order.limitPrice),statuses[order.status],order.status==='filled'?`${formatYen(order.price)} / ${formatYen(order.fee)}`:'—',control]);});
        if (!portfolio.orders.length) stockCellRow(ordersBody,['注文はありません。','','','','','']);
        document.querySelector('#stock-legacy').hidden = !legacy.quantity;
        document.querySelector('#stock-legacy-value').textContent=`${legacy.quantity}口 / 評価額 ${formatYen(legacy.quantity*legacy.price)}。以前の保有分をそのまま残しています。`;
        renderInvestmentTotal();
      };
      const budgetOrder = () => {
        const budget=Number(document.querySelector('#investment-budget').value),ask=stockMarket&&bookFor(stockMarket.quotes[selectedStock]).ask;
        const available=Math.max(0,balance-reservedCash(portfolio));
        const quantity=isValidAmount(budget)&&ask!==null?quantityForBudget(Math.min(budget,available),ask,1):0;
        return {budget,quantity,ask,available};
      };
      const renderInvestmentTotal = () => {
        if (!stockMarket) return;
        const budgetMode=document.querySelector('#stock-input-mode').value==='budget';
        document.querySelector('#stock-budget-fields').hidden=!budgetMode;document.querySelector('#stock-quantity-fields').hidden=budgetMode;
        document.querySelector('#stock-buy-button').textContent=budgetMode?'予算内で購入する':'買い注文';document.querySelector('#stock-sell-button').hidden=budgetMode;
        const sellable=(portfolio.holdings[selectedStock]?.quantity||0)-reservedShares(portfolio,selectedStock);
        document.querySelector('#stock-sell-all').hidden=sellable<=0;document.querySelector('#stock-sell-all').disabled=transactionPending;
        if(budgetMode) {
          const order=budgetOrder(),fee=order.quantity?feeFor(order.ask*order.quantity):0,total=order.quantity*order.ask+fee;
          document.querySelector('#stock-buy-button').disabled=transactionPending||order.quantity<1;
          document.querySelector('#investment-total').textContent=order.quantity?`購入予定 ${order.quantity.toLocaleString('ja-JP')}株 / 使用額 ${formatYen(total)}（手数料 ${formatYen(fee)}）/ 購入後の残高 ${formatYen(balance-total)}`:order.ask===null?'売気配がないため、今は購入できません。':`この予算・買付可能額では1株を購入できません。1株の必要額 ${formatYen(order.ask+feeFor(order.ask))}。金額を増やすか、買付可能な会社を選んでください。`;
          return;
        }
        const quantity=Number(document.querySelector('#investment-quantity').value), type=document.querySelector('#stock-order-type').value;
        const book=bookFor(stockMarket.quotes[selectedStock]), price=Number(document.querySelector('#stock-limit').value);
        document.querySelector('#stock-limit-field').hidden=type!=='limit';
        const estimate=side=>{const p=type==='limit'?price:side==='buy'?book.ask:book.bid;if(!isValidAmount(quantity)||!isValidAmount(p)||!Number.isSafeInteger(p*quantity))return '—';const amount=p*quantity,fee=feeFor(amount);return `${formatYen(side==='buy'?amount+fee:amount-fee)}（手数料 ${formatYen(fee)}）`;};
        document.querySelector('#investment-total').textContent=`買い ${type==='limit'?'最大拘束':'概算必要'}額: ${estimate('buy')} / 売り ${type==='limit'?'指値での':'概算'}受取額: ${estimate('sell')}`;
        const validQuantity=isValidAmount(quantity)&&quantity<=100000&&quantity%Number(document.querySelector('#stock-unit').value)===0;
        const buyPrice=type==='limit'?price:book.ask,buyCost=buyPrice*quantity+feeFor(buyPrice*quantity);
        document.querySelector('#stock-buy-button').disabled=transactionPending||!validQuantity||!isValidAmount(buyPrice)||!Number.isSafeInteger(buyCost)||buyCost>balance-reservedCash(portfolio);
        document.querySelector('#stock-sell-button').disabled=transactionPending||!validQuantity||quantity>sellable||(type==='market'&&book.bid===null);
      };
      const acceptStocks = data => {
        stockMarket=data.market; portfolio=data.portfolio; legacy=data.legacy;
        if(databaseMode)applyAccount(data.account);
        renderInvestment();
      };
      const refreshMarket = async (advance=false) => {
        if(marketLoading||!loggedIn||transactionPending)return;
        marketLoading=true; const version=sessionVersion,request=++marketRequest;
        try {
          let data;
          if(databaseMode)data=await api('stocks');
          else {
            const nextMarket=stockMarket ? advance&&!chartPaused ? advanceMarket(stockMarket) : stockMarket : createMarket();
            const result=chartPaused ? {state:portfolio,balance,fills:[]} : settleOrders(portfolio,nextMarket,balance);
            if(!commitDemo({stockMarket:nextMarket,portfolio:result.state,balance:result.balance},stockNotice()))return;
            data={market:stockMarket,portfolio,legacy:{quantity:demo.quantity,cost:demo.cost,price:demo.price},fills:result.fills};
          }
          if(!loggedIn||version!==sessionVersion||request!==marketRequest)return;
          acceptStocks(data);
          if(data.fills.length) {showNotice(stockNotice(),`${data.fills.length}件の指値注文が約定しました。履歴をご確認ください。`,'success');if(databaseMode)await refreshHistory();}
          else if(stockNotice().dataset.connectionError==='true'){stockNotice().textContent='';stockNotice().className='notice';delete stockNotice().dataset.connectionError;}
        } catch(error){if(version===sessionVersion&&loggedIn){showNotice(stockNotice(),error.message,'error');stockNotice().dataset.connectionError='true';}}
        finally{marketLoading=false;}
      };
      const selectStock = id => {selectedStock=id; if(stockMarket)document.querySelector('#stock-limit').value=stockMarket.quotes[id].price;renderInvestment();};
      stockChoice.addEventListener('change',()=>selectStock(stockChoice.value));
      const showStockTrade=()=>document.querySelector('#stock-trade-section').scrollIntoView({block:'start',behavior:'auto'});
      document.querySelector('#stock-watch-rows').addEventListener('click',event=>{const button=event.target.closest('button[data-symbol]');if(button){selectStock(button.dataset.symbol);showStockTrade();}});
      const resetStockPage=()=>{stockListPage=1;renderStockList();};
      document.querySelector('#stock-search').addEventListener('input',resetStockPage);
      for(const id of ['#stock-sector','#stock-sort','#stock-scope'])document.querySelector(id).addEventListener('change',resetStockPage);
      document.querySelector('#stock-page-prev').addEventListener('click',()=>{stockListPage--;renderStockList();});document.querySelector('#stock-page-next').addEventListener('click',()=>{stockListPage++;renderStockList();});
      document.querySelector('#chart-range').addEventListener('change',()=>{if(stockMarket)renderStockChart(stockMarket.quotes[selectedStock]);});
      for(const selector of ['#investment-quantity','#stock-limit','#stock-order-type','#investment-budget','#stock-input-mode'])document.querySelector(selector).addEventListener('input',renderInvestmentTotal);
      document.querySelectorAll('[data-budget]').forEach(button=>button.addEventListener('click',()=>{document.querySelector('#investment-budget').value=button.dataset.budget==='available'?Math.max(0,balance-reservedCash(portfolio)):button.dataset.budget;renderInvestmentTotal();}));
      const prepareStockSale = id => {selectStock(id);document.querySelector('#stock-input-mode').value='quantity';document.querySelector('#stock-unit').value='1';document.querySelector('#stock-order-type').value='market';document.querySelector('#investment-quantity').value=Math.min(100000,(portfolio.holdings[id]?.quantity||0)-reservedShares(portfolio,id));document.querySelector('#investment-quantity').min=1;document.querySelector('#investment-quantity').step=1;renderInvestmentTotal();showStockTrade();document.querySelector('#investment-pin').focus({preventScroll:true});};
      document.querySelector('#stock-sell-all').addEventListener('click',()=>prepareStockSale(selectedStock));
      document.querySelector('#stock-holdings').addEventListener('click',event=>{const button=event.target.closest('button[data-holding]');if(button)prepareStockSale(button.dataset.holding);});
      document.querySelector('#stock-unit').addEventListener('change',()=>{const unit=Number(document.querySelector('#stock-unit').value),input=document.querySelector('#investment-quantity');input.min=unit;input.step=unit;input.value=unit;renderInvestmentTotal();});
      document.querySelector('#chart-pause').addEventListener('click',()=>{chartPaused=!chartPaused;document.querySelector('#chart-pause').textContent=chartPaused?'練習市場を再開':'練習市場を一時停止';document.querySelector('#chart-pause').setAttribute('aria-pressed',String(chartPaused));if(!chartPaused)refreshMarket(true);else renderInvestment();});
      document.querySelector('#investment-form').addEventListener('submit',event=>{
        event.preventDefault(); if(!stockMarket)return showNotice(stockNotice(),'市場の読み込み後に操作してください。','error');
        const side=event.submitter?.value||'buy',book=bookFor(stockMarket.quotes[selectedStock]);
        const input={symbol:selectedStock,side,type:document.querySelector('#stock-order-type').value,quantity:Number(document.querySelector('#investment-quantity').value),unit:Number(document.querySelector('#stock-unit').value),limitPrice:Number(document.querySelector('#stock-limit').value),expectedPrice:side==='buy'?book.ask:book.bid,pin:document.querySelector('#investment-pin').value};
        if(document.querySelector('#stock-input-mode').value==='budget') {
          const order=budgetOrder();if(side!=='buy'||order.quantity<1)return showNotice(stockNotice(),'予算内で1株以上買える金額を入力してください。','error');
          Object.assign(input,{side:'buy',type:'market',unit:1,quantity:order.quantity,budget:order.budget,expectedPrice:order.ask});
        }
        featureAction(stockNotice(),async()=>{
          marketRequest++;
          let data;
          if(databaseMode) {
            try{data=await api('stock-order',input);}catch(error){try{acceptStocks(await api('stocks'));}catch{}throw error;}
          }
          else {
            if(input.pin!==PIN)throw new Error('暗証番号が違います。');
            const result=placeOrder(portfolio,input,stockMarket,balance,crypto.randomUUID());
            if(!commitDemo({portfolio:result.state,balance:result.balance},stockNotice()))return;
            data={market:stockMarket,portfolio,legacy,order:result.order,fills:result.fills};
          }
          acceptStocks(data);document.querySelector('#investment-pin').value='';
          const order=data.order;
          const completed=order.side==='buy'?`${companyById(order.symbol).name} ${order.quantity}株を購入しました。使用額 ${formatYen(order.amount+order.fee)}（手数料 ${formatYen(order.fee)}）。現在の残高 ${formatYen(balance)}。`:`${companyById(order.symbol).name} ${order.quantity}株を売却しました。残高に ${formatYen(order.amount-order.fee)}戻りました。この売却の損益 ${signedYen(order.profit)}。現在の残高 ${formatYen(balance)}。`;
          showNotice(stockNotice(),order.status==='filled'?completed:'指値注文を受け付けました。約定するまで資金・株数を拘束します。','success');
          if(databaseMode)await refreshHistory();
        });
      });
      document.querySelector('#stock-orders').addEventListener('click',event=>{
        const button=event.target.closest('button[data-cancel]');if(!button)return;
        const field=document.querySelector('#stock-cancel-pin'), pin=field.value;
        if(!/^\d{4}$/.test(pin)) {
          field.focus();
          return showNotice(stockNotice(),'4桁の暗証番号を入力してください。','error');
        }
        featureAction(stockNotice(),async()=>{
          field.value='';
          marketRequest++;
          if(databaseMode) acceptStocks(await api('stock-cancel',{id:button.dataset.cancel,pin}));
          else {
            if(pin!==PIN) throw new Error('暗証番号が違います。');
            const state=cancelOrder(portfolio,button.dataset.cancel);
            if(!commitDemo({portfolio:state},stockNotice()))return;
            renderInvestment();
          }
          showNotice(stockNotice(),'注文を取消し、拘束を解除しました。','success');
        });
      });
      document.querySelector('#stock-legacy-sell').addEventListener('click',()=>featureAction(stockNotice(),async()=>{
        const pin=document.querySelector('#stock-legacy-pin').value;marketRequest++;
        if(databaseMode){const data=await api('invest-sell',{quantity:legacy.quantity,price:legacy.price,pin});applyAccount(data.account);legacy={...data.holding,price:data.market.price};}
        else{if(pin!==PIN)throw new Error('暗証番号が違います。');if(!commitDemo({balance:balance+demo.quantity*demo.price,quantity:0,cost:0},stockNotice()))return;legacy={quantity:0,cost:0,price:demo.price};}
        document.querySelector('#stock-legacy-pin').value='';renderInvestment();showNotice(stockNotice(),'旧インデックス保有分を全口売却しました。','success');if(databaseMode)await refreshHistory();
      }));
      setInterval(()=>{if(!loggedIn||document.hidden||transactionPending)return;if(!document.querySelector('#panel-investment').hidden&&!chartPaused)refreshMarket(true);if(withdrawal&&withdrawal.date!==todayJapan())refreshWithdrawal();},3000);

      const sampleEntries = () => {
        const month = todayJapan().slice(0, 7);
        const previous = new Date(month + "-01T00:00:00Z"); previous.setUTCMonth(previous.getUTCMonth() - 1);
        return [month, previous.toISOString().slice(0, 7)].flatMap(value => [
          { date: value + "-01", cardType: "virtual-card", merchant: "まなびオンライン（サンプル）", amount: 1980, sample: true },
          { date: value + "-01", cardType: "physical-card", merchant: "まなび書店（サンプル）", amount: 1320, sample: true },
          { date: value + "-01", cardType: "physical-card", merchant: "まなびカフェ（サンプル）", amount: 680, sample: true }
        ]);
      };
      const renderStatements = () => {
        const type = document.querySelector("#statement-card").value, month = document.querySelector("#statement-month").value;
        const samples = document.querySelector("#statement-samples").checked ? sampleEntries() : [];
        const entries = [...cardEntries, ...samples].filter(entry => entry.cardType === type && entry.date.slice(0, 7) === month).sort((a, b) => b.date.localeCompare(a.date));
        document.querySelector("#statement-caption").textContent = `${month || "月未選択"} / ${type === "virtual-card" ? "バーチャルカード" : "リアルカード"}`;
        const ownTotal = entries.filter(entry => !entry.sample).reduce((total, entry) => total + BigInt(entry.amount), 0n);
        const sampleTotal = entries.filter(entry => entry.sample).reduce((total, entry) => total + entry.amount, 0);
        document.querySelector("#statement-total").textContent = formatYen(ownTotal);
        document.querySelector("#statement-sample-total").textContent = formatYen(sampleTotal);
        const rows = document.querySelector("#statement-rows"); rows.replaceChildren();
        entries.forEach(entry => {
          const row = document.createElement("tr");
          [entry.date, entry.merchant, formatYen(entry.amount), entry.sample ? "サンプル" : "自分の記録"].forEach(value => { const cell = document.createElement("td"); cell.textContent = value; row.append(cell); });
          rows.append(row);
        });
        if (!entries.length) { const row = document.createElement("tr"), cell = document.createElement("td"); cell.colSpan = 4; cell.textContent = "この月の利用明細はありません。"; row.append(cell); rows.append(row); }
      };
      const refreshStatements = async () => {
        const version = sessionVersion, request = ++statementRequest;
        try {
          const entries = databaseMode ? (await api("statements")).entries : demo.entries;
          if (!loggedIn || version !== sessionVersion || request !== statementRequest) return;
          cardEntries = entries; renderStatements();
        } catch (error) {
          if (!loggedIn || version !== sessionVersion || request !== statementRequest) return;
          showNotice(document.querySelector("#statements-notice"), error.message, "error");
        }
      };
      document.querySelectorAll("#statement-card, #statement-month, #statement-samples").forEach(input => input.addEventListener("change", renderStatements));
      document.querySelector("#statement-refresh").addEventListener("click", refreshStatements);
      document.querySelector("#statement-month").value = todayJapan().slice(0, 7);
      document.querySelector("#card-entry-date").value = todayJapan();
      document.querySelector("#card-entry-date").max = todayJapan();
      document.querySelector("#card-entry-form").addEventListener("submit", event => {
        event.preventDefault();
        const notice = document.querySelector("#statements-notice");
        const input = { cardType: document.querySelector("#statement-card").value, date: document.querySelector("#card-entry-date").value,
          merchant: document.querySelector("#card-entry-merchant").value.trim(), amount: Number(document.querySelector("#card-entry-amount").value) };
        if (!input.date || input.date < "1900-01-01" || input.date > todayJapan() || !input.merchant || input.merchant.length > 100 || !isValidAmount(input.amount)) return showNotice(notice, "利用日・利用先・1円以上の整数の利用額を入力してください。", "error");
        const field = document.querySelector("#card-entry-pin"), pin = field.value;
        if (!/^\d{4}$/.test(pin)) {
          field.focus();
          return showNotice(notice, "4桁の暗証番号を入力してください。", "error");
        }
        featureAction(notice, async () => {
          field.value = "";
          if (databaseMode) {
            const data = await api("card-entry", { ...input, pin }); cardEntries.push(data.entry);
            // Invalidate earlier reads so they cannot hide the new entry.
            statementRequest++;
          } else {
            if (pin !== PIN) throw new Error("暗証番号が違います。");
            if (!commitDemo({ entries: [...cardEntries, { ...input, id: "demo-" + Date.now(), sample: false }] }, notice)) return;
          }
          document.querySelector("#statement-month").value = input.date.slice(0, 7);
          renderStatements(); event.target.reset(); document.querySelector("#card-entry-date").value = todayJapan();
          showNotice(notice, "利用記録を保存しました。口座残高は変わりません。", "success");
        });
      });

      const backgroundKey = () => "manabi-background:" + (databaseMode ? account.id : activeDemoAccount?.id || "demo");
      const backgroundPhotos = new Map([
        ["sakura", "assets/backgrounds/sakura.jpg"],
        ["forest", "assets/backgrounds/forest.jpg"],
        ["sea", "assets/backgrounds/sea.jpg"]
      ]);
      const paintBackground = (target, value) => {
        const photo = backgroundPhotos.get(value.kind);
        const image = photo || (value.kind === "image" ? value.image : "");
        target.style.backgroundColor = value.kind === "default" ? "" : value.color;
        target.style.backgroundImage = value.kind === "default" ? "" : image ? `${photo ? "linear-gradient(#ffffff22, #ffffff22), " : ""}url("${image}")` : "none";
        target.style.backgroundSize = image ? "cover" : "";
        target.style.backgroundPosition = image ? "center" : "";
        if (target === document.body) target.classList.toggle("has-photo-background", Boolean(image));
      };
      const renderBackgroundForm = () => {
        document.querySelectorAll('[name="background-kind"]').forEach(input => input.checked = input.value === backgroundDraft.kind);
        document.querySelector("#background-color").value = backgroundDraft.color;
        paintBackground(document.querySelector("#background-preview"), backgroundDraft);
      };
      const loadBackground = () => {
        background = { kind: "default", color: "#edf3ee", image: "" };
        try {
          const value = JSON.parse(localStorage.getItem(backgroundKey()));
          if (value && (["default", "color", "image"].includes(value.kind) || backgroundPhotos.has(value.kind)) && /^#[0-9a-f]{6}$/i.test(value.color)
            && typeof value.image === "string" && (!value.image || /^data:image\/(png|jpeg|webp);base64,[a-z0-9+/=]+$/i.test(value.image))) background = value;
        } catch { /* The standard background remains usable when storage is unavailable. */ }
        backgroundDraft = { ...background }; paintBackground(document.body, background); renderBackgroundForm();
      };
      document.querySelectorAll('[name="background-kind"]').forEach(input => input.addEventListener("change", () => {
        imageRequest++; imageLoading = false; backgroundDraft.kind = input.value; renderBackgroundForm();
        if (backgroundPhotos.has(input.value)) saveBackground(backgroundDraft);
      }));
      document.querySelector("#background-color").addEventListener("input", event => { imageRequest++; imageLoading = false; backgroundDraft.color = event.target.value; backgroundDraft.kind = "color"; renderBackgroundForm(); });
      document.querySelector("#background-image").addEventListener("change", async event => {
        const file = event.target.files[0], notice = document.querySelector("#background-notice"), request = ++imageRequest;
        imageLoading = false;
        if (!file) return;
        if (!["image/png", "image/jpeg", "image/webp"].includes(file.type) || file.size > 2 * 1024 * 1024) return showNotice(notice, "2MB以下のPNG・JPEG・WebP画像を選んでください。", "error");
        const version = sessionVersion; imageLoading = true;
        try {
          const data = await new Promise((resolve, reject) => { const reader = new FileReader(); reader.onload = () => resolve(reader.result); reader.onerror = () => reject(new Error("画像を読み込めません。")); reader.readAsDataURL(file); });
          const picture = new Image(); picture.src = data; await picture.decode();
          if (version !== sessionVersion || !loggedIn || request !== imageRequest) return;
          backgroundDraft.image = data; backgroundDraft.kind = "image"; renderBackgroundForm();
          showNotice(notice, "プレビューを確認し、背景を保存してください。", "success");
        } catch { if (version === sessionVersion && request === imageRequest) showNotice(notice, "画像を読み込めません。別の画像を選んでください。", "error"); }
        finally { if (request === imageRequest) imageLoading = false; }
      });
      const saveBackground = value => {
        const notice = document.querySelector("#background-notice");
        if (!loggedIn) return;
        if (imageLoading) return showNotice(notice, "画像の読み込みが完了してから保存してください。", "error");
        if (value.kind === "image" && !value.image) return showNotice(notice, "背景画像を選んでください。", "error");
        const saved = { ...value, image: value.kind === "image" ? value.image : "" };
        try { localStorage.setItem(backgroundKey(), JSON.stringify(saved)); }
        catch { return showNotice(notice, "背景を保存できません。画像サイズやブラウザの保存容量を確認してください。", "error"); }
        background = saved; backgroundDraft = { ...saved }; paintBackground(document.body, saved); renderBackgroundForm();
        showNotice(notice, "背景を保存して適用しました。", "success");
      };
      document.querySelector("#background-form").addEventListener("submit", event => { event.preventDefault(); saveBackground(backgroundDraft); });
      document.querySelector("#background-reset").addEventListener("click", () => { imageRequest++; imageLoading = false; saveBackground({ kind: "default", color: "#edf3ee", image: "" }); document.querySelector("#background-image").value = ""; });
      const beginAccountFeatures = () => {
        sessionVersion++; withdrawalRequest++; imageRequest++; imageLoading = false; withdrawal = null; cardEntries = []; holding = { quantity: 0, cost: 0 }; market = null;
        marketRequest++; statementRequest++;
        document.querySelectorAll("#investment-price, #investment-balance, #holding-value, #holding-profit, #investment-total, #stock-total-assets, #stock-overall-profit, #stock-realized-profit, #stock-selected-cost, #stock-available, #stock-sellable, #stock-change, #stock-portfolio-total").forEach(element => element.textContent = "—");
        stockMarket = null; portfolio = emptyPortfolio(); legacy = { quantity: 0, cost: 0, price: 1000 };
        stockListPage = 1; stockListSignature = '';
        document.querySelector('#stock-search').value = '';
        document.querySelector('#stock-sector').value = 'all'; document.querySelector('#stock-sort').value = 'code'; document.querySelector('#stock-scope').value = 'all';
        document.querySelector('#stock-input-mode').value = 'budget'; document.querySelector('#stock-budget-fields').hidden = false; document.querySelector('#stock-quantity-fields').hidden = true;
        document.querySelector('#stock-sell-button').hidden = true; document.querySelector('#stock-sell-all').hidden = true; document.querySelector('#stock-funding').hidden = true;
        document.querySelector('#stock-buy-button').disabled = true;
        renderInvestment();
        document.querySelector("#holding-quantity").textContent = "0 株";
        document.querySelector("#chart-line").setAttribute("points", "");
        document.querySelectorAll('#chart-candles, #chart-volume, #stock-holdings, #stock-orders, #stock-book, #stock-news, #stock-metrics').forEach(element => element.replaceChildren());
        document.querySelector('#stock-legacy').hidden = true;
        document.querySelector("#chart-high").textContent = ""; document.querySelector("#chart-low").textContent = "";
        document.querySelector("#chart-description").textContent = "価格を読み込んでいます。";
        document.querySelector("#chart-updated").textContent = "価格を読み込んでいます。";
        document.querySelector("#withdraw-limit-summary").textContent = "1日の引き出し上限を確認しています。";
        document.querySelector("#settings-limit-summary").textContent = "読み込み中です。";
        chartPaused = false;
        document.querySelector("#chart-pause").textContent = "練習市場を一時停止";
        document.querySelector("#chart-pause").setAttribute("aria-pressed", "false");
        document.querySelector("#statement-month").value = todayJapan().slice(0, 7);
        loadBackground();
      };
      const refreshFeaturePanel = route => {
        if (!loggedIn) return;
        if (route === "withdraw" || route === "settings") refreshWithdrawal(route === "settings");
        if (route === "investment") refreshMarket();
        if (route === "statements") { renderStatements(); refreshStatements(); }
      };

      const cardStates = {
        "virtual-card": { name: "MANABI TARO", tone: "forest", stage: "edit", created: "" },
        "physical-card": { name: "MANABI TARO", tone: "forest", stage: "edit", created: "" }
      };
      const cardToneNames = { forest: "フォレスト", night: "ナイト", ivory: "アイボリー" };
      let currentCardRoute = "virtual-card";
      const cardLabel = (route) => route === "virtual-card" ? "バーチャルカード" : "リアルカード";
      const cardForm = document.querySelector("#card-create-form");
      const cardHolder = document.querySelector("#card-holder");
      const fillCardDetails = (selector, rows) => {
        const container = document.querySelector(selector);
        container.replaceChildren();
        rows.forEach(([label, value]) => {
          const row = document.createElement("div");
          row.className = "receipt-row";
          const term = document.createElement("dt"), detail = document.createElement("dd");
          term.textContent = label; detail.textContent = value;
          row.append(term, detail); container.append(row);
        });
      };
      const renderCard = (route, focus = false) => {
        currentCardRoute = route;
        const state = cardStates[route], label = cardLabel(route);
        document.querySelector("#cards-title").textContent = label + "発行";
        document.querySelector("#new-card").dataset.tone = state.tone;
        document.querySelector("#new-card-kind").textContent = route === "virtual-card" ? "VIRTUAL" : "PHYSICAL";
        document.querySelector("#new-card-chip").hidden = route !== "physical-card";
        document.querySelector("#new-card-name").textContent = state.name.toUpperCase() || "YOUR NAME";
        document.querySelector("#card-preview-caption").textContent = label + "の完成イメージ";
        cardHolder.value = state.name;
        cardForm.querySelectorAll('[name="card-tone"]').forEach(input => input.checked = input.value === state.tone);
        cardForm.hidden = state.stage !== "edit";
        document.querySelector("#card-confirm").hidden = state.stage !== "confirm";
        document.querySelector("#card-done").hidden = state.stage !== "done";
        document.querySelector("#card-error").textContent = "";
        cardHolder.removeAttribute("aria-invalid");
        document.querySelectorAll(".card-kind-nav a").forEach(link => {
          if (link.dataset.cardRoute === route) link.setAttribute("aria-current", "page");
          else link.removeAttribute("aria-current");
        });
        document.querySelectorAll("[data-card-step]").forEach(item => {
          if (item.dataset.cardStep === state.stage) item.setAttribute("aria-current", "step");
          else item.removeAttribute("aria-current");
        });
        const rows = [["カードの種類", label], ["カードカラー", cardToneNames[state.tone]], ["カード名義", state.name], ["用途", "サンプル（決済・配送なし）"]];
        if (state.stage === "confirm") fillCardDetails("#card-confirm-details", rows);
        if (state.stage === "done") {
          document.querySelector("#card-done-text").textContent = label + "のサンプルが完成しました。画面を移動しても、再読み込みまではここで確認できます。";
          fillCardDetails("#card-done-details", [...rows, ["作成日時", state.created]]);
        }
        if (focus) document.querySelector(state.stage === "edit" ? "#card-holder" : state.stage === "confirm" ? "#card-confirm-title" : "#card-done-title").focus({ preventScroll: true });
      };
      cardHolder.addEventListener("input", () => {
        cardStates[currentCardRoute].name = cardHolder.value;
        document.querySelector("#new-card-name").textContent = cardHolder.value.toUpperCase() || "YOUR NAME";
        document.querySelector("#card-error").textContent = "";
        cardHolder.removeAttribute("aria-invalid");
      });
      cardForm.querySelectorAll('[name="card-tone"]').forEach(input => input.addEventListener("change", () => {
        cardStates[currentCardRoute].tone = input.value;
        document.querySelector("#new-card").dataset.tone = input.value;
      }));
      cardForm.addEventListener("submit", event => {
        event.preventDefault();
        const state = cardStates[currentCardRoute];
        if (state.stage !== "edit") return;
        const name = cardHolder.value.trim().replace(/ +/g, " ").toUpperCase();
        if (!/^[A-Z][A-Z -]{0,25}$/.test(name)) {
          const error = document.querySelector("#card-error");
          error.textContent = "名義を半角英字から始まる26文字以内で入力してください。";
          cardHolder.setAttribute("aria-invalid", "true"); cardHolder.focus(); return;
        }
        cardHolder.removeAttribute("aria-invalid");
        state.name = name; state.stage = "confirm"; renderCard(currentCardRoute, true);
      });
      document.querySelector("#card-edit").addEventListener("click", () => { cardStates[currentCardRoute].stage = "edit"; renderCard(currentCardRoute, true); });
      document.querySelector("#card-finish").addEventListener("click", () => {
        const state = cardStates[currentCardRoute];
        if (state.stage !== "confirm") return;
        state.stage = "done";
        state.created = new Intl.DateTimeFormat("ja-JP", { timeZone: "Asia/Tokyo", dateStyle: "medium", timeStyle: "short" }).format(new Date()) + "（日本時間）";
        renderCard(currentCardRoute, true);
      });
      document.querySelector("#card-new").addEventListener("click", () => { cardStates[currentCardRoute].stage = "edit"; renderCard(currentCardRoute, true); });


      // Home, transactions and card screens share in-memory state.
      const tabs = [...document.querySelectorAll(".tab")];
      const panels = [...document.querySelectorAll(".panel")];
      const homeView = document.querySelector("#home-view");
      const transactionView = document.querySelector("#practice");
      const routeNames = ["home", "balance", "deposit", "withdraw", "transfer", "investment", "statements", "settings", "virtual-card", "physical-card", "login", "register"];
      let activeView = "home";
      const viewScroll = { home: 0, transaction: 0, cards: 0, login: 0, register: 0 };
      const routeFromHash = () => {
        const hash = location.hash.slice(1);
        return routeNames.includes(hash) ? hash : hash === "practice" ? "balance" : "home";
      };
      const navigate = (route, push = false, restoreScroll = true) => {
        if (!routeNames.includes(route)) route = "home";
        if (!loggedIn && !["home", "login", "register"].includes(route)) {
          afterLoginRoute = route;
          route = "login";
          history.replaceState(null, "", "#login");
        }
        if (loggedIn && route === "login") route = "balance";
        if (loggedIn && route === "register" && !registrationComplete) route = "balance";
        const nextView = route === "register" ? "register" : route === "login" ? "login" : route === "home" ? "home" : route.endsWith("-card") ? "cards" : "transaction";
        const changedView = activeView !== nextView;
        if (changedView) viewScroll[activeView] = window.scrollY;
        homeView.hidden = nextView !== "home";
        transactionView.hidden = nextView !== "transaction";
        document.querySelector("#header-account").hidden = !loggedIn || ["home", "login", "register"].includes(nextView);
        document.querySelector("#header-home-note").hidden = nextView !== "home";
        document.querySelector("#login-view").hidden = nextView !== "login";
        document.querySelector("#register-view").hidden = nextView !== "register";
        document.querySelector("#login-open").hidden = loggedIn;
        document.querySelector("#register-open").hidden = loggedIn;
        document.querySelector("#logout-button").hidden = !loggedIn;
        document.querySelector("#login-status").textContent = loggedIn ? "ログイン中" : "未ログイン";
        document.querySelector("#cards-view").hidden = nextView !== "cards";
        if (nextView === "cards") renderCard(route);
        if (nextView === "transaction") {
          tabs.forEach((tab) => {
            const selected = tab.id === "tab-" + route;
            tab.setAttribute("aria-selected", String(selected));
            tab.tabIndex = selected ? 0 : -1;
          });
          refreshFeaturePanel(route);
          panels.forEach((panel) => {
            const selected = panel.id === "panel-" + route;
            panel.classList.toggle("is-active", selected);
            panel.hidden = !selected;
          });
        }
        document.querySelectorAll(".global-nav a").forEach((link) => {
          const current = link.hash === "#" + route || (nextView === "cards" && link.hasAttribute("data-card-route"));
          if (current) link.setAttribute("aria-current", "page");
          else link.removeAttribute("aria-current");
        });
        const label = route === "register" ? "新規登録" : route === "login" ? "ログイン" : route === "home" ? "ホーム" : nextView === "cards" ? cardLabel(route) + "発行" : document.querySelector("#tab-" + route).textContent;
        document.title = label + " | まなび銀行";
        activeView = nextView;
        if (push && location.hash !== "#" + route) history.pushState(null, "", "#" + route);
        if (changedView && restoreScroll) {
          const heading = document.querySelector(nextView === "register" ? "#register-title" : nextView === "login" ? "#login-title" : nextView === "home" ? "#home-title" : nextView === "cards" ? "#cards-title" : "#practice-title");
          heading.focus({ preventScroll: true });
          window.scrollTo({ top: viewScroll[nextView], behavior: "instant" });
        }
      };
      tabs.forEach((tab) => tab.addEventListener("click", () => navigate(tab.id.slice(4), true)));
      document.querySelectorAll("[data-tab-target], [data-home-link], [data-card-route], [data-register-link]").forEach((link) => {
        link.addEventListener("click", (event) => {
          if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || event.button > 0) return;
          event.preventDefault();
          if (link.id === "card-statements-link") document.querySelector("#statement-card").value = currentCardRoute;
          navigate(link.hasAttribute("data-register-link") ? "register" : link.hasAttribute("data-home-link") ? "home" : link.dataset.cardRoute || link.dataset.tabTarget, true);
        });
      });

      const refreshDemoAccountChoices = (preferred = document.querySelector('#login-demo-account').value) => {
        const select = document.querySelector('#login-demo-account');
        const accounts = listDemoAccounts(); select.replaceChildren();
        if (!legacyDemoDeleted()) { const legacyOption = document.createElement('option'); legacyOption.value = 'legacy'; legacyOption.textContent = '既存のデモ口座'; select.append(legacyOption); }
        accounts.forEach(value => { const option = document.createElement('option'); option.value = value.id; option.textContent = `${value.name} / ${value.accountNumber}`; select.append(option); });
        if ([...select.options].some(option => option.value === preferred)) select.value = preferred;
        if (!select.options.length) { const option = document.createElement('option'); option.value = ''; option.textContent = '口座がありません。新規登録してください'; select.append(option); }
        document.querySelector('#login-demo-account-field').hidden = databaseMode || !accounts.length && !legacyDemoDeleted();
      };
      const authButtons = () => [...document.querySelectorAll('#login-form button[type=submit], #register-form button[type=submit], #login-open, #register-open')];
      const registerForm = document.querySelector('#register-form');
      const registerError = document.querySelector('#register-error');
      const clearRegisterError = () => {
        registerError.textContent = '';
        registerForm.querySelector('[aria-invalid="true"]')?.removeAttribute('aria-invalid');
      };
      const clearFailedDemoLogin = () => {
        activeDemoAccount = null; PIN = '9314'; account = null; balance = 0; loggedIn = false; registrationComplete = false;
        demo = emptyDemo(); stockMarket = null; market = null; portfolio = emptyPortfolio(); holding = { quantity: 0, cost: 0 }; cardEntries = [];
        sessionVersion++; marketRequest++; statementRequest++; withdrawalRequest++;
        paintBackground(document.body,{kind:'default',color:'#edf3ee',image:''}); document.querySelector('#balance-value').textContent='0 円';
      };
      const showRegisteredAccount = value => {
        const details = document.querySelector('#register-account-details'); details.replaceChildren();
        [['お名前',value.name],['銀行コード',value.bankCode],['支店コード',value.branchCode],['口座番号',value.accountNumber],['初期残高',formatYen(value.balance)]].forEach(([title,text])=>{const dt=document.createElement('dt'),dd=document.createElement('dd');dt.textContent=title;dd.textContent=text;details.append(dt,dd);});
        document.querySelector('#register-form').hidden = true; document.querySelector('#register-success').hidden = false;
        document.querySelector('#register-login-link').parentElement.hidden = true;
      };
      document.querySelector('#register-open').addEventListener('click', () => { if (transactionPending) return; navigate('register',true); document.querySelector('#register-name').focus({preventScroll:true}); });
      registerForm.addEventListener('submit', async event => {
        event.preventDefault(); if (!apiReady || transactionPending || loggedIn) return;
        const name = registerForm.elements.namedItem('name');
        const nameKana = registerForm.elements.namedItem('nameKana');
        const pin = registerForm.elements.namedItem('pin');
        const pinConfirmation = registerForm.elements.namedItem('pinConfirmation');
        const input = { name: name.value.trim(), nameKana: nameKana.value.trim(), pin: pin.value, pinConfirmation: pinConfirmation.value };
        clearRegisterError();
        const invalid = [
          [name, !input.name, 'お名前を入力してください。'],
          [nameKana, !input.nameKana, 'フリガナを入力してください。'],
          [pin, !pin.validity.valid, '暗証番号は半角数字4桁で入力してください。'],
          [pinConfirmation, input.pin !== input.pinConfirmation, '確認用の暗証番号に同じ4桁の番号を入力してください。']
        ].find(([, failed]) => failed);
        if (invalid) {
          const [field, , message] = invalid;
          field.setAttribute('aria-invalid', 'true');
          field.focus();
          registerError.textContent = message;
          return;
        }
        transactionPending = true; authButtons().forEach(button=>button.disabled=true);
        document.querySelector('#register-submit').textContent = '口座を作成しています…';
        try {
          let value;
          if (databaseMode) value = (await api('register',input)).account;
          else { value = await registerDemoAccount(input,emptyDemo()); activeDemoAccount = value; PIN = input.pin; refreshDemoAccountChoices(value.id); }
          applyAccount(value); beginAccountFeatures();
          if (!databaseMode && !loadDemo()) { clearFailedDemoLogin(); throw new Error('口座は登録されましたが、保存データを読み込めません。ログイン画面から再度お試しください。'); }
          loggedIn = true; registrationComplete = true; transactionPending = false;
          document.querySelector('#login-bank').value = value.bankCode; document.querySelector('#login-branch').value = value.branchCode; document.querySelector('#login-account').value = value.accountNumber;
          registerForm.reset(); showRegisteredAccount(value); navigate('register',true);
          document.querySelector('#register-success-title').focus();
          if (databaseMode) await refreshHistory();
        } catch(error) { registerError.textContent = error.message; }
        finally { transactionPending = false; authButtons().forEach(button=>button.disabled=!apiReady); document.querySelector('#register-submit').textContent='登録して口座を作成'; pin.value=''; pinConfirmation.value=''; }
      });
      registerForm.addEventListener('input', clearRegisterError);
      document.querySelector("#login-open").addEventListener("click", () => {
        if (transactionPending) return;
        afterLoginRoute = "balance";
        navigate("login", true);
        const loginField = databaseMode ? "#login-bank" : document.querySelector("#login-demo-account-field").hidden ? "#login-pin" : "#login-demo-account";
        document.querySelector(loginField).focus();
      });
      document.querySelector("#login-pin").addEventListener("input", event => {
        event.target.removeAttribute("aria-invalid");
        document.querySelector("#login-error").textContent = "";
      });
      document.querySelector("#login-form").addEventListener("submit", async event => {
        event.preventDefault();
        if (!apiReady || transactionPending) return;
        const input = document.querySelector("#login-pin");
        document.querySelector("#login-error").textContent = "";
        transactionPending = true; authButtons().forEach(button=>button.disabled=true);
        try {
          const pin = input.value;
          if (databaseMode) {
            const data = await api("login", {
              bankCode: document.querySelector("#login-bank").value.trim(),
              branchCode: document.querySelector("#login-branch").value.trim(),
              accountNumber: document.querySelector("#login-account").value.trim(), pin
            });
            applyAccount(data.account);
          } else {
            refreshDemoAccountChoices();
            const selected = document.querySelector('#login-demo-account').value;
            if (selected === 'legacy') {
              if (legacyDemoDeleted()) throw new Error('この口座は退会済みです。新規登録してください。');
              if (pin !== '9314') throw new Error('暗証番号が違います。4桁の番号を確認してください。');
              activeDemoAccount = null; PIN = '9314';
              applyAccount({id:'legacy-demo',bankCode:'003',branchCode:'024',accountNumber:'1017256',name:'MANABI TARO',nameKana:'マナビ タロウ',balance:0});
            } else { const value = await authenticateDemoAccount(selected,pin); activeDemoAccount=value; PIN=pin; applyAccount(value); }
          }
          beginAccountFeatures();
          if (!databaseMode && !loadDemo()) { clearFailedDemoLogin(); return; }
          loggedIn = true; registrationComplete = false; transactionPending = false; input.value = '';
          input.removeAttribute('aria-invalid');
          navigate(afterLoginRoute,true); if (databaseMode) await refreshHistory();
        } catch(error) {
          const output=document.querySelector('#login-error');output.textContent=error.message;input.setAttribute('aria-invalid','true');input.value='';input.focus();
        } finally {
          transactionPending=false;authButtons().forEach(button=>button.disabled=!apiReady);
        }
      });
      const clearAccountSession = () => {
        const previousDemoAccountId = activeDemoAccount?.id || 'legacy';
        const previousAccount = account;
        demo = emptyDemo();
        imageRequest++; imageLoading = false; withdrawalRequest++;
        document.querySelector('#account-deleted-status').hidden = true;
        document.querySelector('#delete-account-pin').value = '';
        document.querySelector('#delete-account-confirmed').checked = false;
        document.querySelector('#account-bank').textContent = '—'; document.querySelector('#account-branch').textContent = '—'; document.querySelector('#account-number').textContent = '—';
        account = null;
        activeDemoAccount = null; PIN = '9314'; registrationComplete = false;
        sessionVersion++; marketRequest++; statementRequest++;
        withdrawal = null; market = null; stockMarket = null; portfolio = emptyPortfolio(); cardEntries = []; holding = { quantity: 0, cost: 0 };
        paintBackground(document.body, { kind: "default", color: "#edf3ee", image: "" });
        document.querySelector("#transaction-history").hidden = true;
        document.querySelector("#history-rows").replaceChildren();
        loggedIn = false; balance = 0; afterLoginRoute = "balance";
        if (receiptDialog.open) receiptDialog.close();
        receiptLaunch.hidden = true; receiptDetails.replaceChildren(); receiptSequence = 0;
        document.querySelector("#receipt-amount").textContent = "";
        document.querySelector("#receipt-title").textContent = "お取引レシート";
        document.querySelector("#balance-value").textContent = "0 円";
        document.querySelector("#balance-result").hidden = true;
        document.querySelectorAll("#practice form, #login-form, #register-form").forEach(form => form.reset());
        document.querySelector("#stock-cancel-pin").value = "";
        if (databaseMode && previousAccount) { document.querySelector('#login-bank').value=previousAccount.bankCode;document.querySelector('#login-branch').value=previousAccount.branchCode;document.querySelector('#login-account').value=previousAccount.accountNumber; }
        document.querySelector('#register-form').hidden = false; document.querySelector('#register-success').hidden = true; document.querySelector('#register-login-link').parentElement.hidden = false;
        document.querySelector('#register-account-details').replaceChildren(); clearRegisterError();
        if (!databaseMode) { try { refreshDemoAccountChoices(previousDemoAccountId); } catch(error) { document.querySelector('#login-error').textContent=error.message; } }
        document.querySelectorAll("#practice .notice").forEach(item => { item.textContent = ""; item.className = "notice"; });
        Object.keys(cardStates).forEach(key => cardStates[key] = { name: "MANABI TARO", tone: "forest", stage: "edit", created: "" });
        renderCard("virtual-card");
        document.querySelector("#card-confirm-details").replaceChildren();
        document.querySelector("#card-done-details").replaceChildren();
        viewScroll.home = viewScroll.transaction = viewScroll.cards = viewScroll.login = viewScroll.register = 0;
        history.replaceState(null, "", "#home");
        navigate("home");
      };
      document.querySelector("#logout-button").addEventListener("click", async () => {
        if (transactionPending) return;
        const logoutButton = document.querySelector("#logout-button");
        if (logoutButton.disabled) return;
        logoutButton.disabled = true;
        transactionPending = true;
        if (databaseMode) {
          try { await api("logout", {}); }
          catch (error) { transactionPending = false; logoutButton.disabled = false; alert(error.message); return; }
        }
        logoutButton.disabled = false;
        transactionPending = false;
        clearAccountSession();
      });
      const demoAccountExists = () => activeDemoAccount ? listDemoAccounts().some(value => value.id === activeDemoAccount.id) : !legacyDemoDeleted();
      document.querySelector('#delete-account-form').addEventListener('submit', async event => {
        event.preventDefault();
        if (!loggedIn || transactionPending) return;
        const pin = document.querySelector('#delete-account-pin');
        const notice = document.querySelector('#delete-account-notice');
        const confirmed = document.querySelector('#delete-account-confirmed').checked;
        if (!/^\d{4}$/.test(pin.value)) { showNotice(notice, '暗証番号は4桁で入力してください。', 'error'); pin.focus(); return; }
        if (!confirmed) { showNotice(notice, 'データの削除に同意してください。', 'error'); document.querySelector('#delete-account-confirmed').focus(); return; }
        transactionPending = true;
        const controls = [...document.querySelectorAll('#practice button[type=submit], #logout-button')];
        controls.forEach(button => button.disabled = true);
        document.querySelector('#delete-account-submit').textContent = '退会手続き中…';
        try {
          let message = '退会が完了しました。この口座のデータを削除しました。';
          if (databaseMode) {
            const key = backgroundKey();
            await api('delete-account', { pin: pin.value, confirmed });
            try { localStorage.removeItem(key); }
            catch { message += ' このブラウザの背景は削除できませんでした。ブラウザのサイトデータを確認してください。'; }
          } else await deleteDemoAccount(activeDemoAccount?.id || 'legacy', { pin: pin.value, confirmed });
          clearAccountSession();
          document.querySelector('#login-bank').value = ''; document.querySelector('#login-branch').value = ''; document.querySelector('#login-account').value = '';
          const output = document.querySelector('#account-deleted-status'); output.textContent = message; output.hidden = false; output.focus();
        } catch (error) { showNotice(notice, error.message, 'error'); pin.focus(); }
        finally { pin.value = ''; transactionPending = false; controls.forEach(button => button.disabled = false); document.querySelector('#delete-account-submit').textContent = 'データを削除して退会する'; }
      });
      window.addEventListener('storage', event => {
        if (databaseMode || !['manabi-demo-accounts-v1', 'manabi-demo-legacy-deleted-v1', null].includes(event.key)) return;
        try {
          if (loggedIn && !demoAccountExists()) {
            clearAccountSession();
            const output = document.querySelector('#account-deleted-status'); output.textContent = 'この口座は別のタブで退会されました。'; output.hidden = false;
          } else refreshDemoAccountChoices();
        } catch { /* Keep unreadable storage intact and let the next operation report it. */ }
      });
      // Gate form actions as well as screen navigation in this local demo.
      document.addEventListener("submit", event => {
        if (!apiReady && event.target.closest("#login-form, #register-form, #practice, #cards-view")) {
          event.preventDefault(); event.stopImmediatePropagation(); return;
        }
        if (!loggedIn && event.target.closest("#practice, #cards-view")) {
          event.preventDefault(); event.stopImmediatePropagation(); navigate("login", true);
        }
      }, true);
      window.addEventListener("popstate", () => navigate(routeFromHash()));
      window.addEventListener("hashchange", () => navigate(routeFromHash()));
      navigate(routeFromHash(), false, false);

      // 縦・横どちらの配置でも矢印キーで取引タブを移動できるようにする。
      document.querySelector(".tabs").addEventListener("keydown", (event) => {
        if (!["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].includes(event.key)) return;
        event.preventDefault();
        const currentIndex = tabs.indexOf(document.activeElement);
        const direction = event.key === "ArrowRight" || event.key === "ArrowDown" ? 1 : -1;
        const nextTab = tabs[(currentIndex + direction + tabs.length) % tabs.length];
        nextTab.click();
        nextTab.focus({ preventScroll: true });
      });

      // 正しい暗証番号が入力されたときだけ残高を表示する。
      document.querySelector("#balance-form").addEventListener("submit", async (event) => {
        event.preventDefault();
        const pin = document.querySelector("#balance-pin").value;
        if (databaseMode) return performTransaction("balance", { pin }, event.target);
        const notice = document.querySelector("#balance-notice");
        const result = document.querySelector("#balance-result");
        if (pin !== PIN) {
          result.hidden = true;
          showNotice(notice, "暗証番号が違います。", "error");
          return;
        }
        document.querySelector("#balance-value").textContent = formatYen(balance);
        result.hidden = false;
        showNotice(notice, `残高を照会しました。現在の残高: ${formatYen(balance)}`, "success");
        showReceipt("残高照会", balance, balance);
        event.target.reset();
      });

      // 入金額を検証し、残高に加算する。
      document.querySelector("#deposit-form").addEventListener("submit", async (event) => {
        event.preventDefault();
        const amount = Number(document.querySelector("#deposit-amount").value);
        if (databaseMode) return performTransaction("deposit", { amount }, event.target);
        const notice = document.querySelector("#deposit-notice");
        if (!isValidAmount(amount)) {
          showNotice(notice, "入金額は1円以上の整数で入力してください。", "error");
          return;
        }
        if (!Number.isSafeInteger(balance + amount)) {
          showNotice(notice, "残高が取り扱い可能な上限を超えます。", "error");
          return;
        }
        const before = balance;
        if (!commitDemo({ balance: balance + amount }, notice)) return;
        document.querySelector("#balance-value").textContent = formatYen(balance);
        showNotice(notice, `${formatYen(amount)}入金しました。現在の残高: ${formatYen(balance)}`, "success");
        showReceipt("入金", amount, before);
        event.target.reset();
      });

      // 暗証番号、金額、残高を順に確認して出金する。
      document.querySelector("#withdraw-form").addEventListener("submit", async (event) => {
        event.preventDefault();
        const pin = document.querySelector("#withdraw-pin").value;
        const amount = Number(document.querySelector("#withdraw-amount").value);
        if (databaseMode) return performTransaction("withdraw", { pin, amount }, event.target);
        const notice = document.querySelector("#withdraw-notice");
        if (pin !== PIN) {
          showNotice(notice, "暗証番号が違います。", "error");
          return;
        }
        if (!isValidAmount(amount)) {
          showNotice(notice, "出金額は1円以上の整数で入力してください。", "error");
          return;
        }
        resetDemoDay();
        if (demo.limit !== null && amount > Math.max(0, demo.limit - demo.used)) {
          showNotice(notice, `1日の引き出し上限を超えます。今日の残り: ${formatYen(Math.max(0, demo.limit - demo.used))}`, "error"); return;
        }
        if (!Number.isSafeInteger(demo.used + amount)) {
          showNotice(notice, "今日の出金合計が取り扱い可能な上限を超えます。", "error"); return;
        }
        if (amount > balance - reservedCash(portfolio)) {
          showNotice(notice, '未約定の株式注文で拘束中の金額は出金できません。注文を取消すか金額を減らしてください。', 'error'); return;
        }
        if (amount > balance) {
          showNotice(notice, `残高が不足しています。現在の残高: ${formatYen(balance)}`, "error");
          return;
        }
        const before = balance;
        if (!commitDemo({ balance: balance - amount, used: demo.used + amount }, notice)) return;
        refreshWithdrawal();
        document.querySelector("#balance-value").textContent = formatYen(balance);
        showNotice(notice, `${formatYen(amount)}出金しました。現在の残高: ${formatYen(balance)}`, "success");
        showReceipt("出金", amount, before);
        event.target.reset();
      });

      const transferForm = document.querySelector("#transfer-form");
      transferForm.addEventListener("invalid", () => {
        const notice = document.querySelector("#transfer-notice");
        notice.textContent = "";
        notice.className = "notice";
      }, true);
      transferForm.addEventListener("submit", async (event) => {
        event.preventDefault();
        const bankCode = document.querySelector("#transfer-bank").value.trim();
        const branchCode = document.querySelector("#transfer-branch").value.trim();
        const accountNumber = document.querySelector("#transfer-account").value.trim();
        const recipientName = document.querySelector("#transfer-name").value.trim();
        const amount = Number(document.querySelector("#transfer-amount").value);
        const pin = document.querySelector("#transfer-pin").value;
        if (databaseMode) return performTransaction("transfer", { bankCode, branchCode, accountNumber, recipientName, amount, pin }, event.target);
        const notice = document.querySelector("#transfer-notice");

        if (pin !== PIN) {
          showNotice(notice, "暗証番号が違います。", "error");
          return;
        }
        if (amount > balance) {
          showNotice(notice, `残高が不足しています。現在の残高: ${formatYen(balance)}`, "error");
          return;
        }

        if (amount > balance - reservedCash(portfolio)) { showNotice(notice, '未約定の株式注文で拘束中の金額は振込できません。', 'error'); return; }
        const before = balance;
        if (!commitDemo({ balance: balance - amount }, notice)) return;
        document.querySelector("#balance-value").textContent = formatYen(balance);
        showNotice(notice,
          `${recipientName} 様へ ${formatYen(amount)}振り込みました。現在の残高: ${formatYen(balance)}`, "success");
        showReceipt("振込", amount, before, { bankCode, branchCode, accountNumber, recipientName });
        event.target.reset();
      });

      const initialize = async () => {
        const intro = document.querySelector("#login-intro");
        authButtons().forEach(control=>control.disabled=true);
        try {
          const data = location.protocol === "file:" ? { mode: "demo", account: null } : await api("session");
          databaseMode = data.mode === "database";
          document.querySelector("#login-account-fields").hidden = !databaseMode;
          if (!databaseMode) refreshDemoAccountChoices();
          document.querySelector('#register-intro').textContent = databaseMode ? '練習用の口座を作成します。口座番号は自動発行され、残高0円から始まります。' : '練習用の口座をこのブラウザに保存します。口座番号は自動発行され、残高0円から始まります。';
          const bankInput = document.querySelector("#transfer-bank");
          const bankDigits = databaseMode ? 4 : 3;
          bankInput.maxLength = bankDigits;
          bankInput.pattern = `[0-9]{${bankDigits}}`;
          bankInput.placeholder = databaseMode ? "例：0000" : "例：001";
          const bankHelp = document.querySelector("#transfer-bank-help");
          bankHelp.textContent = `半角数字${bankDigits}桁で入力してください。`;
          const externalBanks = Object.entries(data.externalBanks || {});
          if (externalBanks.length) {
            bankHelp.append(" 練習用の他行振込先 " + externalBanks.map(([code, name]) => `${code}（${name}）`).join("、"));
          }
          intro.textContent = databaseMode ? "口座情報と4桁の暗証番号を入力してください。" : "デモ口座を選び、その口座の4桁の暗証番号を入力してください。";
          apiReady = true;
          if (data.account) {
            applyAccount(data.account); loggedIn = true;
            beginAccountFeatures();
            navigate(routeFromHash() === "login" ? afterLoginRoute : routeFromHash(), true, false);
            await refreshHistory();
          }
        } catch (error) {
          intro.textContent = "接続を確認できませんでした。サーバー起動後に再読み込みしてください。";
          document.querySelector("#login-error").textContent = error.message;
        } finally { authButtons().forEach(control=>control.disabled=!apiReady); }
      };
      initialize();
    })();
