(() => {
  const content = document.querySelector('#content');
  const title = document.querySelector('#title');
  const actions = document.querySelector('#actions');
  const feedback = document.querySelector('#feedback');
  const retries = new Map();
  const kinds = {
    ITEMS: ['Item turn-in', 'Hand over items from your inventory'],
    MINING: ['Mining', 'Mine a block or any block in a tag'],
    HUNTING: ['Hunting', 'Kill a mob or any mob in a tag'],
    EXPEDITION: ['Expedition', 'Complete a mining and a hunting goal'],
    ADVANCEMENT: ['Advancement', 'Earn a Minecraft advancement'],
    EVENT: ['Server event', 'Complete a task recorded by the server'],
    LOGIN: ['Daily check-in', 'Join the server once per UTC day'],
    PLAYTIME: ['Active play', 'Play for a set number of minutes'],
    FISHING: ['Fishing', 'Catch fish that count in Minecraft statistics'],
    CONTRACT: ['Custom contract', 'Combine two to five goals in any order'],
  };
  const mining = kind => kind === 'MINING' || kind === 'EXPEDITION';
  const hunting = kind => kind === 'HUNTING' || kind === 'EXPEDITION';
  const gameplay = kind => mining(kind) || hunting(kind) || kind === 'PLAYTIME' || kind === 'FISHING';
  const goalKinds = ['ITEMS', 'MINING', 'HUNTING', 'LOGIN', 'PLAYTIME', 'FISHING'];
  const worldKinds = ['MINING', 'HUNTING', 'PLAYTIME', 'FISHING'];
  const targets = { ITEMS: ['ITEM', 'item'], MINING: ['BLOCK', 'block'], HUNTING: ['MOB', 'mob'] };
  const units = { ITEMS: 'Items to turn in', MINING: 'Blocks to mine', HUNTING: 'Mobs to hunt',
    PLAYTIME: 'Active minutes', FISHING: 'Fish to catch' };
  const kindLabel = kind => kinds[kind]?.[0] || kind;
  const dimensionLabel = id => ({ 'minecraft:overworld': 'Overworld', 'minecraft:the_nether': 'Nether', 'minecraft:the_end': 'The End' })[id] || id || 'Any dimension';
  const headings = {
    TRANSFER: 'Transfer', PAYMENT: 'Request payment', MARKET_SALE: 'Marketplace sale',
    MARKET_HOLD: 'Coins reserved', MARKET_PAYOUT: 'Marketplace payment received', MARKET_REFUND: 'Reservation refunded',
    REWARD: 'Reward paid', GRANT: 'Server reward',
    FUND: 'Treasury funded', REFILL: 'Treasury auto-refill', REFILL_SETTINGS: 'Refill settings',
    RULE: 'Reward rule saved', PAUSE: 'Payout status changed',
  };
  const e = value => String(value ?? '').replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
  const money = value => Number(value).toLocaleString('en-US', { maximumFractionDigits: 2 });
  const number = value => /^[0-9]{1,7}$/.test(value) ? Number(value) : 0;
  const coinNumber = value => /^(?:[0-9]{1,7}(?:[.,][0-9]{1,2})?|[.,][0-9]{1,2})$/.test(value)
    ? Number(value.replace(',', '.')) : 0;
  const status = value => value[0] + value.slice(1).toLowerCase();
  const reference = entry => 'SB-' + entry.id.slice(0, 8).toUpperCase();
  const displayCard = value => String(value).match(/.{1,4}/g).join(' ');
  let state;
  let screen;
  let active;
  let generation = 0;
  let timer;
  let doing = false;
  let cardNumber;
  let target;
  let requestId;
  let linkId;
  let rewardId;
  let receipt;
  let receiptBack;
  let audit;
  let draft;
  let grantDraft;
  let grantResult;
  let resumeRequest;
  let catalogSequence = 0;
  let catalogType;
  let catalogSlot;
  let catalogGoal;
  let catalogTags;

  function id() {
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    return Array.from(bytes, (byte, index) => ([4, 6, 8, 10].includes(index) ? '-' : '') + byte.toString(16).padStart(2, '0')).join('');
  }

  async function send(op, fields = {}, mutation = false) {
    const retryKey = op + JSON.stringify(fields);
    const call = (mutation && retries.get(retryKey)) || id();
    const reply = await parent.slateBankQuery(window, op, { ...fields, call });
    if (mutation) {
      if (reply.call || reply.data) retries.delete(retryKey);
      else if (active) retries.set(retryKey, call);
    }
    return reply;
  }

  function notify(message, error = false) {
    feedback.hidden = !message;
    feedback.textContent = message || '';
    feedback.toggleAttribute('data-error', error);
  }

  function button(key, label, style = '') {
    return '<button type="button" class="action ' + style + '" data-do="' + key + '">' + e(label) + '</button>';
  }

  function row(key, label, detail, glyph, tail = '') {
    return '<button type="button" class="item" data-do="' + key + '">' +
      (glyph ? '<span class="tile" aria-hidden="true">' + glyph + '</span>' : '') +
      '<span class="meta"><strong>' + e(label) + '</strong><small>' + e(detail) + '</small></span>' +
      (tail || '<span class="chevron next" aria-hidden="true"></span>') + '</button>';
  }

  function ticket(pairs) {
    return '<dl class="ticket">' + pairs.map(([label, value]) => '<div><dt>' + e(label) + '</dt><dd>' + e(value) + '</dd></div>').join('') + '</dl>';
  }

  function field(key, label, opts = {}) {
    return '<label class="field">' + e(label) + '<input name="' + key + '" type="' + (opts.type || 'text') + '"' +
      (opts.decimal ? ' inputmode="decimal"' : opts.numeric ? ' inputmode="numeric"' : '') + (opts.readonly ? ' readonly' : '') + (opts.disabled ? ' disabled' : '') +
      ' maxlength="' + (opts.max || 55) + '" autocomplete="off" placeholder="' + e(opts.placeholder) + '" value="' +
      e(opts.value) + '"></label>';
  }

  function form(inner, op) {
    return '<form class="stack" id="bank-form" data-op="' + op + '">' + inner + '</form>';
  }

  function submit(label) {
    return '<button type="submit" class="action primary" form="bank-form">' + e(label) + '</button>';
  }

  function coins(value) {
    return '<div class="amount"><strong>' + e(value) + '</strong><span class="coin" aria-hidden="true"></span><small>coins</small></div>';
  }

  function cardFace(interactive = false) {
    const lastFour = state.issued ? state.last4 : '••••';
    return '<span class="card-header"><span class="card-brand"><i aria-hidden="true"></i>Slate Bank</span>' +
      (interactive ? '<span class="chevron next card-open" aria-hidden="true"></span>' : '') + '</span>' +
      '<span class="card-chip" aria-hidden="true"></span><span class="card-info"><strong class="num">•••• •••• ' +
      e(lastFour) + '</strong><small>' + e(state.name) + '</small></span>';
  }

  function signed(value) { return (value < 0 ? '−' : '+') + money(Math.abs(value)); }
  function numberTail(value) { return '<strong class="num' + (value > 0 ? ' plus' : '') + '">' + signed(value) + '</strong>'; }
  function entryTitle(entry) {
    if (entry.fromReserve) return 'Paid from reservation';
    if (entry.type === 'TRANSFER') return entry.amount < 0 ? 'Transfer sent' : 'Transfer received';
    if (entry.type === 'PAYMENT') return entry.amount < 0 ? 'Request paid' : 'Request payment received';
    if (entry.type === 'MARKET_SALE') return entry.amount < 0 ? 'Marketplace purchase' : 'Marketplace sale';
    return headings[entry.type];
  }

  function replace(label, markup, footer = '', preserve = false) {
    const scroll = preserve ? content.scrollTop : 0;
    title.textContent = label;
    content.innerHTML = markup;
    actions.innerHTML = footer;
    content.scrollTop = scroll;
  }

  function requests(entries) {
    return '<div class="list">' + entries.map(entry => row('request:' + entry.id, entry.note || 'Payment request',
      (entry.incoming ? 'From ' : 'To ') + entry.peer + ' · ' + status(entry.status), entry.incoming ? '↙' : '↗',
      '<strong class="num">' + money(entry.amount) + '</strong>')).join('') + '</div>';
  }

  function activity(entries, auditMode) {
    return '<div class="list">' + entries.map(entry => auditMode ?
      row('audit:' + entry.id, headings[entry.type], entry.type === 'GRANT'
        ? entry.actor + ' → ' + entry.recipient + ' · ' + money(entry.amount) + ' coins'
        : entry.actor + ' · ' + (entry.note || (money(entry.amount) + ' coins')), '✓') :
      row('receipt:' + entry.id, entryTitle(entry), entry.note ? entry.peer + ' · ' + entry.note : entry.peer,
        entry.amount > 0 ? '↙' : '↗', numberTail(entry.amount))).join('') + '</div>';
  }

  function rewardGroup(label, rules) {
    return rules.length ? '<section><h2>' + label + '</h2><div class="list">' + rules.map(rule =>
      row('reward:' + rule.id, rule.title, objectiveSummary(rule) + ' · ' + rule.status,
        rule.kind === 'ITEMS' ? '□' : '⚑', rule.automatic ? '<strong class="num plus">+' + money(rule.payout) + ' / block</strong>' :
          numberTail(rule.payout))).join('') + '</div></section>' : '';
  }

  function objectiveSummary(rule) {
    if (rule.goals.length > 1) return rule.goals.filter(goal => goal.progress >= goal.units).length + '/' + rule.goals.length + ' goals';
    const goal = rule.goals[0];
    if (rule.automatic) return goal.target + ' · ' + rule.claimsToday + '/' + rule.limit + ' today';
    if (goal.kind === 'ITEMS') return goal.quantity + ' × ' + goal.target;
    if (goal.kind === 'MINING' || goal.kind === 'HUNTING' || goal.kind === 'FISHING' || goal.kind === 'PLAYTIME') {
      return kindLabel(goal.kind) + ' ' + goalValue(goal, goal.progress) + ' / ' + goalValue(goal, goal.units);
    }
    return kindLabel(goal.kind);
  }

  function goalValue(goal, value) {
    return goal.kind === 'PLAYTIME' ? Math.floor(value / 60) + ':' + String(value % 60).padStart(2, '0') : value;
  }

  function progressRows(rule) {
    return rule.goals.map(goal => {
      const verb = { ITEMS: 'Turn in', MINING: 'Mine', HUNTING: 'Hunt' }[goal.kind];
      const label = verb ? verb + ' ' + goal.target : kindLabel(goal.kind);
      return '<div class="objective"><div><strong>' + e(label) + '</strong><span class="num">' +
        goalValue(goal, goal.progress) + ' / ' + goalValue(goal, goal.units) + '</span></div><progress aria-label="' + e(label) +
        '" value="' + goal.progress + '" max="' + goal.units + '"></progress></div>';
    }).join('');
  }

  function show(next) {
    screen = next;
    notify('');
    render();
  }

  function render(preserve = false) {
    const ready = state?.rules.filter(rule => rule.ready) || [];
    switch (screen) {
      case 'loading':
        replace('Bank', '<p class="note">Connecting to the server…</p>');
        break;
      case 'unavailable':
        replace('Bank', '<p class="note">The Bank app could not reach the server.</p>', button('refresh', 'Retry', 'primary'));
        break;
      case 'issue':
        replace('Bank', '<div class="stack"><div class="card">' + cardFace() +
          '</div><h2>Open your account</h2><p class="note">Earn server coins and send them to other players.</p>' +
          ticket([['Cardholder', state.name], ['Opening balance', '0 coins']]) + '</div>',
          '<div class="' + (state.admin ? 'split' : '') + '">' + (state.admin ? button('admin', 'Server bank') : '') + button('issue', 'Get a card', 'primary') + '</div>');
        break;
      case 'home':
        replace('Bank', '<div class="stack"><div><small>Available balance</small>' + coins(money(state.balance)) + '</div>' +
          '<button type="button" class="card" data-do="card" aria-label="My card">' + cardFace(true) + '</button>' +
          '<div class="split">' + button('send', '↗  Send', 'primary') + button('requests', '↙  Requests' + (state.open ? ' · ' + state.open : '')) + '</div>' +
          '<div class="list">' + row('earn', 'Earn coins', ready.length ? ready.length + (ready.length === 1 ? ' reward available' : ' rewards available') : 'Server rewards', '◈') +
          row('activity', 'Activity', state.unread ? state.unread + ' new' : 'Transfers and rewards', '✓') +
          (state.admin ? row('admin', 'Server bank', 'Treasury and reward rules', '⚑') : '') + '</div></div>', '', preserve);
        break;
      case 'card':
        replace('My card', '<div class="stack"><div class="card">' + cardFace() + '</div>' +
          (cardNumber ? field('number', 'Card number', { value: displayCard(cardNumber), readonly: true }) +
            '<div class="split">' + button('copy', 'Copy number', 'primary') + button('hide', 'Hide number') + '</div>' :
            button('reveal', 'Show card number')) + '</div>');
        break;
      case 'send':
        replace('Send coins', form(field('card', 'Card number', { numeric: true, max: 20, value: target?.card, placeholder: '0000 0000 0000' }) +
          '<p class="note">Paste a card number shared by the recipient.</p>', 'lookup'), submit('Find recipient'));
        break;
      case 'amount':
        replace('Send coins', '<div class="stack">' + ticket([['To', target.name], ['Status', target.online ? 'Online' : 'Offline'],
          ['Available', money(state.balance) + ' coins']]) + form(field('amount', 'Amount in coins', { decimal: true, value: target.amount, max: 10 }), 'amount') + '</div>',
          submit('Review transfer'));
        break;
      case 'review': {
        const request = target.request && state.requests.find(entry => entry.id === target.request);
        const insufficient = state.balance < target.amount;
        const detail = request ? [['For', request.note || 'Payment request']] : [['Card', '•••• ' + target.card.replace(/[^0-9]/g, '').slice(-4)]];
        replace(request ? 'Review payment' : 'Review transfer', '<div class="stack">' + coins(money(target.amount)) +
          ticket([['To', target.name], ...detail, ['Available', money(state.balance) + ' coins'], ...(insufficient ? [] :
            [['Balance after', money(state.balance - target.amount) + ' coins']])]) +
          (insufficient ? '<p class="note">You still need ' + money(target.amount - state.balance) + ' coins.</p>' : '') + '</div>',
          insufficient ? button('earn-pay', 'Find rewards', 'primary') :
            button('pay', (request ? 'Pay ' : 'Send ') + money(target.amount) + ' coins', 'primary'));
        break;
      }
      case 'requests': {
        const open = state.requests.filter(entry => entry.status === 'OPEN');
        const past = state.requests.filter(entry => entry.status !== 'OPEN');
        replace('Payment requests', '<div class="stack"><section><h2>Open</h2>' + (open.length ? requests(open) :
          '<p class="note">No open requests.</p>') + '</section>' + (past.length ? '<section><h2>Past requests</h2>' + requests(past) + '</section>' : '') +
          '</div>', button('new-request', 'New request', 'primary'), preserve);
        break;
      }
      case 'new-request':
        replace('Request coins', form(field('name', 'Request from player', { max: 16, placeholder: 'Minecraft username' }) +
          field('amount', 'Amount in coins', { decimal: true, max: 10 }) + field('note', 'Note (optional)', { placeholder: 'e.g. Dock supplies' }) +
          '<p class="note">Requests expire after 48 hours.</p>', 'request'), submit('Create request'));
        break;
      case 'request': {
        const request = activeRequest();
        if (!request) { show('requests', 'home'); break; }
        const props = [[request.incoming ? 'From' : 'To', request.peer], ['Status', status(request.status)]];
        if (request.note) props.push(['For', request.note]);
        if (request.status === 'OPEN') props.push(['Expires', new Date(request.expires).toLocaleString()]);
        const linked = state.history.find(entry => entry.request === request.id);
        let footer = '';
        if (request.status === 'OPEN') footer = request.incoming ?
          '<div class="split">' + button('decline', 'Decline') + button('review-request', 'Review payment', 'primary') + '</div>' :
          (state.messenger && typeof parent.slateMessengerOpenThread === 'function' ?
            '<div class="split">' + button('cancel', 'Cancel request') + button('share-request', 'Send in Messages', 'primary') + '</div>' :
            button('cancel', 'Cancel request'));
        else if (linked) footer = button('receipt:' + linked.id, 'View receipt', 'primary');
        replace('Payment request', '<div class="stack">' + coins(money(request.amount)) + ticket(props) + '</div>', footer);
        break;
      }
      case 'activity':
        replace('Activity', state.history.length ? activity(state.history, false) : '<p class="note">Transfers and rewards will appear here.</p>', '', preserve);
        break;
      case 'receipt':
        replace('Transaction', '<div class="stack"><div class="stack center"><span class="tile" aria-hidden="true">✓</span><h2>' +
          e(entryTitle(receipt)) + '</h2>' + coins(signed(receipt.amount)) + '</div>' + ticket([
            ['Status', receipt.fromReserve ? 'Released from reserved coins' : 'Completed'],
            [receipt.amount < 0 ? 'To' : 'From', receipt.peer], ['Balance after', money(receipt.balance) + ' coins'],
            ...(receipt.note ? [['Reason', receipt.note]] : []),
            ['Reference', reference(receipt)],
          ]) + '</div>', button('done', 'Done', 'primary'));
        break;
      case 'earn': {
        const enabled = state.rules.filter(rule => rule.active);
        replace('Earn coins', '<div class="stack">' + (enabled.length ?
          rewardGroup('Ready now', ready) + rewardGroup('Automatic', enabled.filter(rule => rule.automatic)) +
          rewardGroup('In progress', enabled.filter(rule => rule.status === 'In progress')) +
          rewardGroup('Available', enabled.filter(rule => rule.status === 'Available' || rule.status === 'Needs items.')) +
          rewardGroup('Other rewards', enabled.filter(rule => !rule.automatic && !rule.ready && !['In progress', 'Available', 'Needs items.'].includes(rule.status))) :
          '<p class="note">There are no active rewards on this server yet.</p>') + '</div>',
          resumeRequest ? button('resume-payment', 'Return to payment', 'quiet') : '', preserve);
        break;
      }
      case 'reward': {
        const rule = state.rules.find(entry => entry.id === rewardId);
        if (!rule) { show('earn', 'home'); break; }
        const payout = money(rule.payout) + (rule.payout === 1 ? ' coin' : ' coins');
        const props = [['Payout', payout + (rule.automatic ? ' per block' : '')], ['Status', rule.status]];
        if (rule.automatic) props.push(['Block', rule.goals[0].target], ['Paid today', rule.claimsToday + ' / ' + rule.limit]);
        if (rule.goals.some(goal => worldKinds.includes(goal.kind))) props.push(['Dimension', dimensionLabel(rule.dimension)]);
        if (rule.kind !== 'ADVANCEMENT') props.push(['Limits reset', '00:00 UTC']);
        if (rule.daily && rule.goals.some(goal => worldKinds.includes(goal.kind))) props.push(['Progress resets', '00:00 UTC']);
        const notes = [];
        if (rule.automatic) notes.push('Coins arrive automatically when you mine an eligible block. Recorded player placements do not pay.');
        if (rule.goals.some(goal => goal.kind === 'MINING')) notes.push('Each block position counts once per day.');
        if (rule.goals.some(goal => goal.kind === 'PLAYTIME')) notes.push('Time stops counting after 45 seconds of inactivity.');
        if (rule.kind === 'CONTRACT' && rule.goals.some(goal => goal.kind === 'ITEMS')) notes.push('The listed items are taken on payout.');
        replace('Reward', '<div class="stack"><h2>' + e(rule.title) + '</h2><p class="note">' +
          e(kindLabel(rule.kind)) + '</p>' + (rule.automatic ? '' : progressRows(rule)) + ticket(props) +
          notes.map(note => '<p class="note">' + e(note) + '</p>').join('') + '</div>',
          rule.ready ? button('claim', rule.kind === 'ITEMS' ? 'Turn in items' : 'Claim reward', 'primary') : '');
        break;
      }
      case 'admin':
        replace('Server bank', '<div class="stack"><div><small>Reward treasury · ' + (state.paused ? 'Paused' : 'Paying') + '</small>' +
          coins(money(state.treasury)) + '</div><div class="list">' + row('rules', 'Reward rules', state.rules.filter(rule => rule.active).length + ' enabled', '⚑') +
          row('grant', 'Grant reward', 'Pay a player from the treasury', '↗') +
          (state.refill ? row('refill', 'Daily auto-refill', state.refill.enabled ? 'Target ' + money(state.refill.target) + ' coins' : 'Off', '↙') : '') +
          row('audit', 'Audit log', 'Payouts, transfers and changes', '✓') + '</div></div>',
          '<div class="split">' + button('pause', state.paused ? 'Resume' : 'Pause payouts') + button('fund', 'Fund treasury', 'primary') + '</div>');
        break;
      case 'audit':
        replace('Audit log', state.audit.length ? activity(state.audit, true) : '<p class="note">Operations will appear here.</p>', '', preserve);
        break;
      case 'audit-detail':
        replace('Audit entry', '<div class="stack"><h2>' + e(headings[audit.type]) + '</h2>' +
          ticket([['Actor', audit.actor], ['Recipient', audit.recipient], ['Amount', money(audit.amount)],
            ...(audit.note ? [['Details', audit.note]] : []), ['Time', new Date(audit.time).toLocaleString()], ['Reference', reference(audit)]]) + '</div>');
        break;
      case 'rules':
        replace('Reward rules', '<div class="list">' + state.rules.map(rule => row('rule:' + rule.id, rule.title,
          (rule.active ? 'Enabled' : 'Paused') + ' · ' + money(rule.paid) + ' / ' + money(rule.budget) + ' coins today',
          '⚑', numberTail(rule.payout))).join('') + '</div>', button('new-rule', 'Add rule', 'primary'), preserve);
        break;
      case 'rule': renderRule(); break;
      case 'catalog': {
        const label = { ITEM: 'item', BLOCK: 'block', MOB: 'mob' }[catalogType];
        const filters = catalogType === 'ITEM' ? '' : '<div class="split">' +
          button('catalog-entries', catalogType === 'BLOCK' ? 'Blocks' : 'Mobs', catalogTags ? '' : 'primary') +
          button('catalog-tags', 'Tags', catalogTags ? 'primary' : '') + '</div>';
        const search = content.querySelector('[name=search]')?.value || '';
        replace('Choose ' + label, '<div class="stack">' + filters +
          field('search', 'Search by ' + (catalogTags ? 'tag' : label) + ' or mod', { type: 'search', value: search }) +
          '<div class="list" id="catalog"></div></div>');
        listItems(search);
        break;
      }
      case 'fund':
        replace('Fund treasury', form(ticket([['Treasury now', money(state.treasury) + ' coins']]) +
          field('amount', 'Coins to issue', { numeric: true, max: 7 }) + field('reason', 'Reason'), 'fund'), submit('Issue to treasury'));
        break;
      case 'refill':
        replace('Daily auto-refill', form(ticket([['Treasury now', money(state.treasury) + ' coins'],
          ...(state.refill.enabled ? [['Next check', new Date(state.refill.nextCheck).toISOString().slice(0, 10) + ' · 00:00 UTC']] : [])]) +
          '<label class="check"><input name="enabled" type="checkbox"' + (state.refill.enabled ? ' checked' : '') + '> Enable daily refill</label>' +
          field('target', 'Target balance in coins', { value: state.refill.target || '', numeric: true, max: 7, placeholder: '500' }) +
          '<p class="note">Once per UTC day, the treasury is brought up to the target if its balance is lower.</p>', 'auto-refill'),
          submit('Save refill settings'));
        break;
      case 'grant':
        replace('Grant reward', form(ticket([['Treasury now', money(state.treasury) + ' coins']]) +
          field('name', 'Minecraft username', { value: grantDraft.name, max: 16 }) +
          field('amount', 'Amount in coins', { value: grantDraft.amount, numeric: true, max: 7 }) +
          field('reason', 'Reason on the receipt', { value: grantDraft.reason }), 'grant-preview'), submit('Review reward'));
        break;
      case 'grant-review':
        replace('Review reward', '<div class="stack">' + coins(money(grantDraft.amount)) + ticket([
          ['To', grantDraft.name], ['Status', grantDraft.online ? 'Online' : 'Offline'], ['Reason', grantDraft.reason],
          ['Treasury after', money(state.treasury - grantDraft.amount) + ' coins'],
        ]) + '</div>', button('confirm-grant', 'Grant ' + money(grantDraft.amount) + ' coins', 'primary'));
        break;
      case 'grant-result':
        replace('Reward granted', '<div class="stack"><div class="stack center"><span class="tile" aria-hidden="true">✓</span>' +
          '<h2>' + e(grantResult.name) + '</h2>' + coins(money(grantResult.amount)) + '</div>' +
          ticket([['Reason', grantDraft.reason], ['Reference', reference({ id: grantResult.reference })]]) + '</div>', button('admin', 'Done', 'primary'));
        break;
    }
  }

  function choice(key, label, value, options, readOnly) {
    if (readOnly) return ticket([[label, value]]);
    return '<div class="choice"><span class="choice-label">' + e(label) + '</span><button type="button" class="choice-trigger" data-do="choice:' + key +
      '" aria-expanded="false" aria-controls="choices-' + key + '" aria-label="' + e(label + ': ' + value) + '">' + e(value) +
      '</button><div class="choice-panel" id="choices-' + key + '" hidden>' +
      options.map(([option, name, hint]) => '<button type="button" class="choice-option" data-do="' + key + ':' + e(option) +
        '" aria-pressed="' + (name === value) + '"><strong>' + e(name) + '</strong>' + (hint ? '<small>' + e(hint) + '</small>' : '') + '</button>').join('') +
      '</div></div>';
  }

  function renderRule(preserve = false) {
    const readOnly = Boolean(draft.existing);
    const numeric = (key, label) => field(key, label, { numeric: true, value: draft[key], max: 7 });
    const kind = choice('kind', 'Trigger', kindLabel(draft.kind),
      Object.entries(kinds).map(([key, [label, hint]]) => [key, label, hint]), readOnly);
    let ruleSource = '';
    if (draft.kind === 'ITEMS') {
      ruleSource = readOnly ? ticket([['Item', draft.item]]) : button('catalog:ITEM', draft.item || 'Choose item');
      ruleSource += '<div class="split">' + numeric('quantity', 'Items per payout') + numeric('payout', 'Coins per payout') + '</div>';
    } else if (draft.kind === 'CONTRACT') {
      ruleSource = contractForm(readOnly) + numeric('payout', 'Coins per payout');
    } else if (gameplay(draft.kind)) {
      if (mining(draft.kind)) {
        const block = readOnly ? ticket([['Block', draft.block || draft.source]]) : button('catalog:BLOCK', draft.block || 'Choose block');
        if (draft.kind === 'MINING') {
          ruleSource += choice('mode', 'Payout method', draft.automatic ? 'Pay per block' : 'Claim after goal', [
            ['manual', 'Claim after goal', 'Mine a set number and claim in Bank'],
            ['automatic', 'Pay per block', 'Credit coins as eligible blocks are mined'],
          ], readOnly);
        }
        ruleSource += draft.automatic ? block : '<div class="split">' + block + numeric('quantity', 'Blocks to mine') + '</div>';
      }
      if (hunting(draft.kind)) {
        ruleSource += '<div class="split">' + (readOnly ? ticket([['Mob', draft.mob || draft.source]]) :
          button('catalog:MOB', draft.mob || 'Choose mob')) +
          numeric(draft.kind === 'EXPEDITION' ? 'secondaryQuantity' : 'quantity', 'Mobs to hunt') + '</div>';
      }
      if (draft.kind === 'PLAYTIME' || draft.kind === 'FISHING') ruleSource += numeric('quantity', units[draft.kind]);
      ruleSource += worldChoice(readOnly);
      ruleSource += numeric('payout', draft.automatic ? 'Coins per block' : 'Coins per payout');
    } else {
      if (draft.kind === 'ADVANCEMENT') ruleSource = field('source', 'Advancement ID', { max: 100, value: draft.source, disabled: readOnly });
      if (draft.kind === 'EVENT') ruleSource = '<p class="note">Use the rule ID in /slatebank event.</p>';
      if (draft.kind === 'LOGIN') ruleSource = '<p class="note">A player can claim this after their first join of each UTC day.</p>';
      ruleSource += numeric('payout', 'Coins per payout');
    }
    const limits = draft.kind === 'ADVANCEMENT' || includesLogin() ? numeric('budget', 'Rule budget / day') :
      '<div class="split">' + numeric('limit', draft.automatic ? 'Paid blocks / player / day' : 'Payouts / player / day') +
      numeric('budget', 'Rule budget / day') + '</div>';
    replace(readOnly ? 'Edit rule' : 'New rule', form(field('title', 'Name', { max: 36, value: draft.title }) +
      field('id', 'Rule ID', { max: 40, value: draft.id, disabled: readOnly, placeholder: 'town-supply' }) + kind + ruleSource + limits +
      '<label class="check"><input name="active" type="checkbox"' + (draft.active ? ' checked' : '') + '> Rule enabled</label>', 'rule'),
      submit('Save rule'), preserve);
  }

  function worldChoice(readOnly) {
    const worlds = state.dimensions || [];
    return choice('world', 'Dimension', dimensionLabel(draft.dimension),
      [['-1', 'Any dimension'], ...worlds.map((key, index) => [String(index), dimensionLabel(key)])], readOnly);
  }

  function includesLogin() {
    return draft.kind === 'LOGIN' || (draft.kind === 'CONTRACT' && draft.goals.some(goal => goal.kind === 'LOGIN'));
  }

  function contractForm(readOnly) {
    const goals = draft.goals;
    const cards = goals.map((goal, index) => {
      const [type, name] = targets[goal.kind] || [];
      const item = !type ? '' : readOnly ? ticket([[name[0].toUpperCase() + name.slice(1), goal.target || goal.source]]) :
        button('catalog:' + type + ':' + index, goal.target || 'Choose ' + name);
      const amount = goal.kind === 'LOGIN' ? '<p class="note">One login each UTC day.</p>' :
        field('goal-' + index, units[goal.kind], { numeric: true, value: goal.quantity, max: 4 });
      return '<div class="objective"><div><strong>' + e(kindLabel(goal.kind)) + '</strong>' +
        (readOnly ? '' : '<button type="button" class="choice-remove" aria-label="Remove ' + e(kindLabel(goal.kind)) +
          '" data-do="remove-goal:' + index + '">Remove</button>') + '</div>' + item + amount + '</div>';
    }).join('');
    const available = goalKinds.filter(kind => !goals.some(goal => goal.kind === kind));
    const add = !readOnly && goals.length < 5 ? choice('goal', 'Objectives', 'Add goal',
      available.map(kind => [kind, ...kinds[kind]]), false) : '';
    const schedule = includesLogin() ? '<p class="note">Daily check-in contracts reset at 00:00 UTC and pay once per player each day.</p>' :
      '<label class="check"><input name="daily" type="checkbox"' + (draft.daily ? ' checked' : '') + (readOnly ? ' disabled' : '') +
      '> Reset progress daily (UTC)</label>';
    return cards + add + (goals.some(goal => worldKinds.includes(goal.kind)) ? worldChoice(readOnly) : '') + schedule;
  }

  function captureRule(formElement) {
    const input = formElement.elements;
    for (const key of ['title', 'id', 'source', 'payout', 'quantity', 'secondaryQuantity', 'limit', 'budget']) {
      if (input.namedItem(key)) draft[key] = input.namedItem(key).value.trim();
    }
    if (draft.kind === 'CONTRACT') {
      draft.goals.forEach((goal, index) => {
        const field = input.namedItem('goal-' + index);
        if (field) goal.quantity = field.value.trim();
      });
      if (input.namedItem('daily') && !draft.existing) draft.daily = input.namedItem('daily').checked;
    }
    draft.active = input.namedItem('active').checked;
  }

  async function listItems(search) {
    const sequence = ++catalogSequence;
    const result = await send('catalog', { search, type: catalogType, tags: catalogTags });
    const list = document.querySelector('#catalog');
    if (sequence !== catalogSequence || !list || screen !== 'catalog') return;
    catalogItems = result.items || [];
    const labels = new Map();
    for (const item of catalogItems) {
      const label = item.name + '\n' + item.mod;
      labels.set(label, (labels.get(label) || 0) + 1);
    }
    list.innerHTML = catalogItems.length ? catalogItems.map((item, index) => {
      const ambiguous = labels.get(item.name + '\n' + item.mod) > 1;
      return row('item:' + index, item.name, ambiguous ? item.mod + ' · ' + item.id.split(':')[1] : item.mod, '');
    }).join('') : '<p class="note">No matching items.</p>';
  }
  let catalogItems = [];

  async function reload(quiet = false) {
    const current = generation;
    const reply = await send('view', linkId ? { link: linkId } : {});
    if (!active || current !== generation) return false;
    if (reply.error || !reply.data) {
      if (!quiet) {
        show('unavailable');
        notify(reply.error || 'The server did not reply.', true);
      }
      return false;
    }
    const previous = state;
    state = reply.data;
    if (!quiet) show(state.issued ? 'home' : 'issue');
    else if (!previous || JSON.stringify({ ...previous, time: 0 }) !== JSON.stringify({ ...state, time: 0 })) {
      if (['home', 'requests', 'activity', 'earn', 'reward', 'request', 'admin', 'rules', 'audit'].includes(screen)) render(true);
    }
    return true;
  }

  async function act(op, fields, onSuccess, mutation = true) {
    if (doing) return;
    doing = true;
    const current = generation;
    notify('');
    for (const button of actions.querySelectorAll('button')) button.disabled = true;
    try {
      const reply = await send(op, fields, mutation);
      if (!active || current !== generation) return;
      if (reply.error) notify(reply.error, true);
      else {
        if (mutation) await reload(true);
        if (active && current === generation) onSuccess(reply.data || reply);
      }
    } finally {
      if (current === generation) {
        doing = false;
        for (const button of actions.querySelectorAll('button')) button.disabled = false;
      }
    }
  }

  function openReceipt(entry, back) {
    receipt = entry;
    receiptBack = back;
    show('receipt');
  }

  function activeRequest() {
    return state.requests.find(entry => entry.id === requestId) ||
      (state.linkedRequest?.id === requestId ? state.linkedRequest : undefined);
  }

  function reviewRequest() {
    const request = activeRequest();
    if (!request || request.status !== 'OPEN') { show('request', 'requests'); return; }
    target = { request: request.id, name: request.peer, amount: request.amount };
    show('review', 'request');
  }

  document.addEventListener('submit', event => {
    event.preventDefault();
    const input = event.target.elements;
    const value = key => input.namedItem(key)?.value.trim() || '';
    switch (event.target.dataset.op) {
      case 'lookup':
        act('lookup', { card: value('card') }, data => { target = { ...data, card: value('card') }; show('amount', 'send'); }, false);
        break;
      case 'amount': {
        const amount = coinNumber(value('amount'));
        if (amount < .01 || amount > 1000000) { notify('Enter an amount from 0.01 to 1,000,000.', true); return; }
        target.amount = amount;
        show('review', 'amount');
        break;
      }
      case 'request':
        act('request', { name: value('name'), amount: coinNumber(value('amount')), note: value('note') }, data => {
          requestId = data.id; show('request', 'requests');
        });
        break;
      case 'fund':
        act('fund', { amount: number(value('amount')), reason: value('reason') }, () => show('admin'));
        break;
      case 'auto-refill': {
        const enabled = input.namedItem('enabled').checked;
        const target = number(value('target'));
        if (target > 1000000 || (enabled && target < 1)) {
          notify('Enter a treasury target from 1 to 1,000,000 coins.', true);
          return;
        }
        act('auto-refill', { enabled, target }, () => show('admin'));
        break;
      }
      case 'grant-preview': {
        const amount = number(value('amount'));
        const reason = value('reason');
        if (amount < 1 || amount > 1000000) { notify('Enter a whole amount from 1 to 1,000,000.', true); return; }
        if (!reason) { notify('Enter a reward reason.', true); return; }
        act('grant-target', { name: value('name') }, data => {
          grantDraft = { recipient: data.id, name: data.name, online: data.online, amount, reason };
          show('grant-review');
        }, false);
        break;
      }
      case 'rule':
        captureRule(event.target);
        act('rule', { id: draft.id, title: draft.title, kind: draft.kind, source: draft.source, amount: number(String(draft.payout)),
          quantity: draft.automatic ? 1 : number(String(draft.quantity)), limit: number(String(draft.limit)), budget: number(String(draft.budget)),
          secondary: draft.secondary || '', secondaryQuantity: number(String(draft.secondaryQuantity)),
          goals: (draft.goals || []).map(goal => ({ kind: goal.kind, source: goal.source, quantity: number(String(goal.quantity)) })),
          daily: !!draft.daily, automatic: !!draft.automatic, dimension: draft.dimension || '', active: draft.active }, () => show('rules', 'admin'));
        break;
    }
  });

  document.addEventListener('input', event => {
    if (screen === 'catalog' && event.target.name === 'search') listItems(event.target.value);
  });

  function setChoice(trigger, open) {
    trigger.setAttribute('aria-expanded', String(open));
    const panel = document.getElementById(trigger.getAttribute('aria-controls'));
    panel.hidden = !open;
    if (open) (panel.querySelector('[aria-pressed=true]') || panel.querySelector('button'))?.focus();
  }

  function choose(key, callback) {
    captureRule(content.querySelector('form'));
    callback();
    renderRule(true);
    content.querySelector('[data-do="choice:' + key + '"]')?.focus({ preventScroll: true });
  }

  document.addEventListener('click', event => {
    const control = event.target.closest('[data-do]');
    const key = control?.dataset.do;
    const expanded = content.querySelector('.choice-trigger[aria-expanded=true]');
    if (expanded && !expanded.parentElement.contains(event.target)) setChoice(expanded, false);
    if (!key || doing) return;
    const [action, value, slot] = key.split(':');
    switch (action) {
      case 'refresh': reload(); break;
      case 'issue': act('issue', {}, () => show('home')); break;
      case 'send': target = undefined; show('send', 'home'); break;
      case 'card': cardNumber = undefined; show('card', 'home'); break;
      case 'reveal': act('card', {}, data => { cardNumber = data.number; render(); }, false); break;
      case 'hide': cardNumber = undefined; render(); notify(''); break;
      case 'copy': act('copy', { number: displayCard(cardNumber) }, data => notify(data.copied ? 'Card number copied.' : 'Could not copy.'), false); break;
      case 'requests': show('requests', 'home'); break;
      case 'request': requestId = value; show('request', 'requests'); break;
      case 'new-request': show('new-request', 'requests'); break;
      case 'share-request':
        act('share-request', { id: requestId }, data => {
          if (!parent.slateBankShareRequest(window, data.contact, requestId)) notify('Messages is unavailable.', true);
        }, false);
        break;
      case 'review-request': reviewRequest(); break;
      case 'cancel':
      case 'decline': act(action, { id: requestId }, () => show('request', 'requests')); break;
      case 'earn': resumeRequest = undefined; show('earn', 'home'); break;
      case 'earn-pay': resumeRequest = target.request; show('earn', 'home'); break;
      case 'resume-payment': requestId = resumeRequest; resumeRequest = undefined; reviewRequest(); break;
      case 'pay':
        if (target.request) act('pay', { id: target.request }, data => openReceipt(data.entry, 'request'));
        else act('transfer', { card: target.card, amount: target.amount }, data => openReceipt(data.entry, 'home'));
        break;
      case 'activity': show('activity', 'home'); act('read', { through: state.time }, () => {}, false); break;
      case 'receipt': openReceipt(state.history.find(entry => entry.id === value), screen); break;
      case 'done': if (!parent.slateBankReturnToDelivery(window)) show(receiptBack, 'home'); break;
      case 'reward': rewardId = value; show('reward', 'earn'); break;
      case 'claim': act('claim', { id: rewardId }, data => openReceipt(data.entry, 'earn')); break;
      case 'admin': show('admin', state.issued ? 'home' : 'issue'); break;
      case 'audit':
        if (value) {
          audit = state.audit.find(entry => entry.id === value);
          show('audit-detail');
        } else show('audit');
        break;
      case 'rules': show('rules', 'admin'); break;
      case 'pause': act('pause', { paused: !state.paused }, () => show('admin')); break;
      case 'fund': show('fund', 'admin'); break;
      case 'refill': if (state.refill) show('refill', 'admin'); break;
      case 'grant':
        grantDraft = {};
        show('grant');
        break;
      case 'confirm-grant':
        act('grant', { recipient: grantDraft.recipient, amount: grantDraft.amount, reason: grantDraft.reason }, data => {
          grantResult = data;
          show('grant-result');
        });
        break;
      case 'new-rule':
        draft = { id: '', title: '', kind: 'ITEMS', source: '', quantity: '1', secondaryQuantity: '1',
          payout: '25', budget: '100', limit: '1', active: false, daily: false, goals: [] };
        show('rule', 'rules');
        break;
      case 'rule':
        draft = { ...state.rules.find(entry => entry.id === value), existing: true };
        draft.item = draft.goals.find(goal => goal.kind === 'ITEMS')?.target;
        draft.block = draft.goals.find(goal => goal.kind === 'MINING')?.target;
        draft.mob = draft.goals.find(goal => goal.kind === 'HUNTING')?.target;
        show('rule', 'rules');
        break;
      case 'choice': setChoice(control, control.getAttribute('aria-expanded') === 'false'); break;
      case 'kind':
        choose('kind', () => {
          if (draft.kind === value) return;
          draft.kind = value;
          draft.source = '';
          draft.item = '';
          draft.block = '';
          draft.mob = '';
          draft.secondary = '';
          draft.dimension = '';
          draft.goals = [];
          draft.daily = false;
          draft.automatic = false;
        });
        break;
      case 'world': choose('world', () => { draft.dimension = state.dimensions[Number(value)] || ''; }); break;
      case 'mode': choose('mode', () => { draft.automatic = value === 'automatic'; }); break;
      case 'goal':
        choose('goal', () => {
          if (draft.goals.length >= 5 || draft.goals.some(goal => goal.kind === value)) return;
          draft.goals.push({ kind: value, source: '', quantity: value === 'PLAYTIME' ? '10' : '1' });
        });
        break;
      case 'remove-goal': choose('goal', () => { draft.goals.splice(Number(value), 1); }); break;
      case 'catalog':
        captureRule(content.querySelector('form'));
        catalogType = value;
        catalogSlot = value === 'MOB' && draft.kind === 'EXPEDITION' ? 'secondary' : 'source';
        catalogGoal = slot === undefined ? undefined : Number(slot);
        catalogTags = false;
        show('catalog');
        break;
      case 'catalog-entries':
      case 'catalog-tags':
        catalogTags = action === 'catalog-tags';
        render();
        content.querySelector('[name=search]').focus();
        break;
      case 'item': {
        const item = catalogItems[Number(value)];
        if (catalogGoal === undefined) {
          draft[catalogSlot] = item.id;
          draft[{ ITEM: 'item', BLOCK: 'block', MOB: 'mob' }[catalogType]] = item.name;
        } else {
          draft.goals[catalogGoal].source = item.id;
          draft.goals[catalogGoal].target = item.name;
        }
        show('rule', 'rules');
        break;
      }
    }
  });

  window.slateBankBack = () => {
    if (doing) return;
    const expanded = content.querySelector('.choice-trigger[aria-expanded=true]');
    if (expanded) {
      setChoice(expanded, false);
      expanded.focus({ preventScroll: true });
      return;
    }
    const backs = {
      send: 'home', amount: 'send', requests: 'home', request: 'requests', 'new-request': 'requests',
      activity: 'home', card: 'home', earn: 'home', reward: 'earn', rules: 'admin', rule: 'rules',
      catalog: 'rule', fund: 'admin', refill: 'admin', grant: 'admin', 'grant-review': 'grant', 'grant-result': 'admin',
      audit: 'admin', 'audit-detail': 'audit',
    };
    if (screen === 'receipt') {
      if (!parent.slateBankReturnToDelivery(window)) show(receiptBack);
    }
    else if (screen === 'review') show(target.request ? 'request' : 'amount');
    else if (screen === 'admin') show(state.issued ? 'home' : 'issue');
    else if (backs[screen]) show(backs[screen]);
    else parent.slateBankClose(window);
  };
  document.querySelector('#back').addEventListener('click', window.slateBankBack);

  window.slateBankStart = (snapshot, link, message, deliveryReceipt) => {
    active = true;
    generation++;
    state = snapshot.data;
    linkId = link;
    target = undefined;
    cardNumber = undefined;
    resumeRequest = undefined;
    requestId = state?.linkedRequest?.id;
    if (state?.linkedReceipt) openReceipt(state.linkedReceipt, 'activity');
    else show(state ? (requestId ? 'request' : state.issued ? 'home' : 'issue') : 'unavailable');
    if (!state) notify(snapshot.error || 'The server did not reply.', true);
    else if (message || (linkId && !requestId)) notify(message || 'This payment request is unavailable.', true);
    else if (deliveryReceipt && !state.linkedReceipt) notify('This transaction receipt is unavailable.', true);
    timer = setInterval(() => { if (!doing && state) reload(true); }, 2000);
  };

  window.slateBankStop = () => {
    active = false;
    generation++;
    doing = false;
    cardNumber = undefined;
    clearInterval(timer);
    show('loading');
  };
})();
