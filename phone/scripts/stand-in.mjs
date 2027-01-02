// A small stand-in for the server app, kept in memory, to try several phones without a Frappe site:
// `MII_SERVER=stand-in node scripts/serve.mjs`. The real rules are in mii/api.py.
import { randomBytes, randomInt, randomUUID } from 'node:crypto';

const teams = new Map(), phones = new Map(), codes = new Map(), reports = new Map();
const refuse = (error, message) => ({ error, message });
const addPhone = (team, name) => {
  const phone = { id: randomUUID(), token: randomUUID(), name, team, seen: Date.now(), removed: false };
  phones.set(phone.token, phone);
  return { token: phone.token, phone: phone.id, shop: team.name };
};
const phonesOf = (team) => [...phones.values()].filter((p) => p.team === team && !p.removed);

// A shop named "Mail" may have bills e-mailed. They only go into `outbox`, which the tests can ask for.
const outbox = new Map();

// A shop named "Plans" has to choose a plan, as on a site where that is on.
const plans = [
  { title: 'Free', price: '', free: true, privacy: 'We analyse all you share: sales, items, prices, the names of customers and staff, and how you use the app.', support: 'Help by email, when we have time.' },
  { title: 'Private', price: 'K100 a month', free: false, privacy: 'We analyse nothing. We only store your data so that your phones can share it.', support: 'Help by email or WhatsApp within one working day.' },
];
const settings = (team) => ({
  currency: team.currency, items: false, stock: false, plan: team.plan ?? null, ask: team.name === 'Plans' && !team.plan,
  waiting: team.plan === 'Private', analysed: team.plan === 'Free' ? 'Everything' : 'Nothing',
  email: team.name === 'Mail',
});

const open = {
  start: ({ shop, phone, currency = 'ZMW' }) => {
    const team = { id: randomUUID(), name: shop, currency, seq: 0, records: new Map(), recovery: null };
    teams.set(team.id, team);
    return addPhone(team, phone);
  },
  join: ({ code, phone }) => {
    const clean = code.replace(/[^0-9a-z]/gi, '').toUpperCase();
    const invited = codes.get(clean);
    const team = (invited && invited.until > Date.now() ? invited.team : null) ?? [...teams.values()].find((t) => t.recovery?.code === clean);
    codes.delete(clean);
    return team ? addPhone(team, phone) : refuse('code', 'That code is wrong or too old. Ask for a new one.');
  },
  keep_report: ({ sealed }) => { const id = randomBytes(6).toString('hex'), stop = randomUUID(); reports.set(id, { sealed, stop, version: 0 }); return { id, stop }; },
  change_report: ({ id, stop, sealed }) => {
    const r = reports.get(id);
    if (!r || r.stop !== stop) return refuse('gone', 'This link is no longer here.');
    Object.assign(r, { sealed, version: r.version + 1 });
    return { version: r.version };
  },
  read_report: ({ id, have }) => {
    const r = reports.get(id);
    if (!r) return refuse('gone', 'This is no longer here.');
    return have === r.version ? { same: true, version: r.version } : { sealed: r.sealed, version: r.version };
  },
  outbox: () => ({ mails: [...outbox.values()] }),
  stop_report: ({ id, stop }) => { if (reports.get(id)?.stop === stop) reports.delete(id); return {}; },
};
const forPhones = {
  invite: (me) => { const code = String(randomInt(1e8)).padStart(8, '0'); codes.set(code, { team: me.team, until: Date.now() + 600_000 }); return { code }; },
  recovery: (me) => {
    const code = [...randomBytes(16)].map((b) => '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'[b % 32]).join('');
    me.team.recovery = { code, at: Date.now() };
    return { code };
  },
  phones: (me) => ({
    recovery: me.team.recovery && Math.floor((Date.now() - me.team.recovery.at) / 1000),
    phones: phonesOf(me.team).map((p) => ({ id: p.id, name: p.name, me: p === me, seen: Math.floor((Date.now() - p.seen) / 1000) })),
  }),
  name_phone: (me, { name }) => { me.name = name; return {}; },
  remove_phone: (me, { phone }) => { const p = phonesOf(me.team).find((x) => x.id === phone); if (p) p.removed = true; return {}; },
  set_currency: (me, { currency }) => { me.team.currency = currency; return settings(me.team); },
  plans_offered: () => ({ how_to_pay: 'Send it to 0977 000 000 with the name of your shop.', contact: 'help@example.com', places_left: 12, plans }),
  choose_plan: (me, { plan }) => { me.team.plan = plan; return settings(me.team); },
  erpnext_status: () => ({ connected: false }),
  // A Fi that only exists here. The real one is in mii/fi.py.
  fi_status: (me) => me.team.fi ?? { connected: false },
  connect_fi: (me, { link, expenses, purchases }) => /^fi:\/\/link\?site=.+&code=\w+$/.test(link)
    ? me.team.fi = { connected: true, site: 'https://fi.example.com', name: 'Test books', expenses, purchases, reports: true, problem: null, sent: 1, waiting: 0, failed: [] }
    : refuse('fi', 'Paste the whole link from Fi.'),
  use_fi: (me, { expenses, purchases }) => Object.assign(me.team.fi, { expenses, purchases }),
  retry_fi: (me) => me.team.fi,
  disconnect_fi: (me) => { me.team.fi = null; return { connected: false }; },
  send_fi_report: (me, report) => { me.team.reported = report; return me.team.fi; },
  fi_report: (me) => me.team.reported ?? {},
  email_bills: (me, { bills }) => ({
    results: bills.map(({ key, customer, sales, message }) => {
      const who = me.team.records.get(`customer ${customer}`)?.doc;
      const theirs = sales.every((id) => me.team.records.get(`sale ${id}`)?.doc.customer === customer);
      if (!who?.email || !theirs) return { key, sent: false, message: who?.email ? 'This bill is not shared with the server yet.' : 'This customer has no e-mail address.' };
      if (!outbox.has(key)) outbox.set(key, { to: who.email, sales: sales.length, message });
      return { key, sent: true };
    }),
  }),
  sync: (me, { cursor, changes }) => {
    const { team } = me, accepted = [], refused = [];
    me.seen = Date.now();
    for (const c of changes) {
      const key = `${c.kind} ${c.id}`, old = team.records.get(key);
      if ((old?.rev ?? 0) !== Number(c.rev)) { if (old) refused.push(old); continue; }
      const record = { key, kind: c.kind, id: c.id, rev: ++team.seq, doc: c.doc, by: { ...old?.by, [me.id]: c.change } };
      team.records.set(key, record);
      accepted.push(record);
    }
    const news = new Set([...refused, ...[...team.records.values()].filter((r) => r.rev > Number(cursor))]);
    return {
      accepted: accepted.map(({ kind, id, rev }) => ({ kind, id, rev })),
      records: [...news].filter((r) => !accepted.includes(r)).sort((a, b) => a.rev - b.rev).map((r) => ({ kind: r.kind, id: r.id, rev: r.rev, doc: r.doc, yours: r.by[me.id] ?? null })),
      cursor: team.seq, more: false, settings: settings(team),
    };
  },
};

export async function standIn(req, res) {
  // As in mii/api.py, where it goes to the app that is live in Mii Settings. This is no real one.
  if (req.url.endsWith('mii.api.android_app')) return res.writeHead(302, { location: '/files/mii-pos.apk' }).end();
  let text = '';
  for await (const part of req) text += part;
  const method = req.url.split('mii.api.')[1], body = JSON.parse(text || '{}');
  const me = phones.get(req.headers['x-mii-phone']);
  const message = open[method] ? open[method](body)
    : !forPhones[method] ? refuse('server', 'The stand-in server cannot do that')
      : !me || me.removed ? refuse('removed', 'This phone is no longer part of the shop') : forPhones[method](me, body);
  res.writeHead(200, { 'content-type': 'application/json' }).end(JSON.stringify({ message }));
}
