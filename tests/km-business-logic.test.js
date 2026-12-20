// Regression coverage for slab lifecycle and invoice calculations.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const html = fs.readFileSync('km-pwa.html', 'utf8');
function extractFunction(name) {
  const marker = 'function ' + name + '(';
  const start = html.indexOf(marker);
  assert.notEqual(start, -1, 'Missing function: ' + name);
  const open = html.indexOf('{', start);
  let depth = 0, quote = null, escaped = false;
  for (let i = open; i < html.length; i++) {
    const ch = html[i];
    if (quote) {
      if (escaped) escaped = false;
      else if (ch.charCodeAt(0) === 92) escaped = true;
      else if (ch === quote) quote = null;
      continue;
    }
    if (ch === '"' || ch === "'" || ch === '`') { quote = ch; continue; }
    if (ch === '{') depth++;
    if (ch === '}' && --depth === 0) return html.slice(start, i + 1);
  }
  throw new Error('Unclosed function: ' + name);
}
const num = value => {
  const n = Number.parseFloat(String(value ?? '').replace(/,/g, ''));
  return Number.isFinite(n) ? n : 0;
};
function runFunction(name, extra = {}) {
  const context = { num, Math, Date, Number, String, Array, Set, Map, ...extra };
  vm.createContext(context);
  if (name === 'slabSalesProgress' || name === 'finalizeExpiredSlabs') vm.runInContext(extractFunction('calculateSlabSalesProgress'), context);
  const fn = extractFunction(name);
  vm.runInContext(fn + ';globalThis.__testFn = ' + name + ';', context);
  return context.__testFn;
}

{
  const db = {
    bills: [
      { outletId: 7, deliveryStatus: 'Delivered', date: '2026-12-02T10:00:00Z', total: 5000, extra: 0 },
      { outletId: 7, deliveryStatus: 'Pending', date: '2026-12-03T10:00:00Z', total: 9000, extra: 0 },
      { outletId: 8, deliveryStatus: 'Delivered', date: '2026-12-02T10:00:00Z', total: 3000, extra: 0 }
    ],
    ledger: [
      { outletId: 7, type: 'Payment Received', amount: -2000, date: '2026-12-03T10:00:00Z' },
      { outletId: 7, type: 'Due Added', amount: 4000, date: '2026-12-03T10:00:00Z' },
      { outletId: 7, type: 'Payment Received', amount: -7000, date: '2026-12-20T10:00:00Z' }
    ]
  };
  const calculateSlabSalesProgress = runFunction('calculateSlabSalesProgress', { db });
  const slabSalesProgress = runFunction('slabSalesProgress', { db, calculateSlabSalesProgress });
  const progress = slabSalesProgress({ outletId: 7, startDate: '2026-12-01', endDate: '2026-12-10', progress: 0 });
  assert.equal(progress, 7000, 'Slab counts delivered sales and received payments only inside the slab dates');
  assert.equal(slabSalesProgress({ outletId: 7, progress: 123 }), 123, 'Legacy slabs retain saved progress');
  const frozen = { outletId: 7, startDate: '2026-12-01', endDate: '2026-12-10', target: 6000, finalSales: 6200, finalized: true };
  assert.equal(slabSalesProgress(frozen), 6200, 'Finalized slab progress is read from its immutable snapshot');
  const expiredDb = { slabs: [{ id: 1, outletId: 7, startDate: '2026-12-01', endDate: '2026-12-06', target: 6000 }], bills: db.bills, ledger: db.ledger };
  const storage = { setItem() {} };
  const calculate = runFunction('calculateSlabSalesProgress', { db: expiredDb });
  const finalize = runFunction('finalizeExpiredSlabs', { db: expiredDb, calculateSlabSalesProgress: calculate, localStorage: storage, KEY: 'test', kmCurrentRole: null, kmApplyingRemote: false, kmCloudSaveQueue: Promise.resolve(), kmSaveSharedData: async()=>{}, kmSetSyncStatus:()=>{} });
  finalize();
  assert.equal(expiredDb.slabs[0].finalized, true, 'Expired slabs are automatically finalized');
  assert.equal(expiredDb.slabs[0].result, 'Successful', 'Expired slab result is saved as successful or failed');
  assert.equal(expiredDb.slabs[0].finalSales, 7000, 'Final sales are snapshotted at expiry');
}

{
  const lineDiscountAmount = runFunction('lineDiscountAmount');
  const cart = [
    { qty: 2, price: 100, fixedPrice: true, discountPct: 50, discountFixed: 20 },
    { qty: 5, price: 100, fixedPrice: false, discountPct: 10, discountFixed: 5 }
  ];
  const document = {
    getElementById(id) {
      return { value: ({ extra: '10', billDiscountPct: '10', billDiscountAmt: '20' })[id] };
    }
  };
  const billTotals = runFunction('billTotals', { cart, document, lineDiscountAmount });
  const totals = billTotals();
  assert.equal(totals.gross, 700);
  assert.equal(totals.lineDiscount, 75);
  assert.equal(totals.invoiceDiscountBase, 425, 'Fixed-price lines are excluded from invoice discount');
  assert.equal(totals.billDiscount, 62.5);
  assert.equal(totals.final, 572.5);
}

{
  const db = {
    bills: [
      { invoiceNo: 'KM-01' },
      { invoiceNo: 'KM-03' },
      { invoiceNo: 'OLD-04' }
    ],
    ledger: [
      { outletId: 2, companyId: 'km', amount: -250, type: 'Payment Received' },
      { outletId: 2, companyId: 'km', amount: 100, type: 'Due Added' }
    ]
  };
  const nextInvoiceNo = runFunction('nextInvoiceNo', { db });
  assert.equal(nextInvoiceNo('km'), 'KM-04');
  db.bills = db.bills.filter(b => b.invoiceNo !== 'KM-03');
  assert.equal(nextInvoiceNo('km'), 'KM-05', 'Deleted invoices do not cause invoice number reuse');
  const outletPreviousDue = runFunction('outletPreviousDue', {
    db: {
      ...db,
      bills: [{ outletId: 2, companyId: 'km', deliveryStatus: 'Delivered', total: 1000 }]
    }
  });
  assert.equal(outletPreviousDue(2, 'km'), 850, 'Outstanding includes delivered bills and signed ledger adjustments');
}

for (const required of ['submitDeliveryConfirmation', 'reviewDeliveryConfirmation', 'renderDeliveryConfirmations']) {
  assert.ok(html.includes('function ' + required + '('), 'Missing delivery workflow function: ' + required);
}

{
  const cart = [{ id: 11, name: 'Test product', price: 100, qty: 2 }];
  let renders = 0;
  const updateLinePrice = runFunction('updateLinePrice', {
    cart,
    document: { getElementById() { return { value: '' }; } },
    renderCart() { renders++; }
  });
  updateLinePrice(11, '85');
  assert.equal(cart[0].price, 85, 'Invoice unit price can be overridden without changing the product master');
  assert.equal(renders, 1, 'Changing invoice unit price refreshes bill totals');
}

{
  const box = { innerHTML: '' };
  const fields = { salesFrom: { value: '2026-12-01' }, salesTo: { value: '2026-12-31' }, salesReport: box };
  const renderSalesReport = runFunction('renderSalesReport', {
    db: { bills: [
      { date: '2026-12-02T10:00:00Z', total: 1250, deliveryStatus: 'Delivered', outletName: 'Outlet A' },
      { date: '2026-12-03T10:00:00Z', total: 750, deliveryStatus: 'Pending', outletName: 'Outlet B' },
      { date: '2026-11-30T10:00:00Z', total: 9000, deliveryStatus: 'Delivered', outletName: 'Outside range' }
    ] },
    document: { getElementById(id) { return fields[id] || null; } },
    money: n => '৳' + n,
    esc: x => String(x)
  });
  renderSalesReport();
  assert.ok(box.innerHTML.includes('মোট বিল</small><strong>2</strong>'), 'Sales report respects the selected date range');
  assert.ok(box.innerHTML.includes('৳2000'), 'Sales report totals selected invoices');
  assert.ok(!box.innerHTML.includes('Outside range'), 'Sales report excludes invoices outside the date range');
}

for (const required of ['renderOutletDirectory', 'chooseBillProduct', 'updateLinePrice', 'renderSalesReport']) {
  assert.ok(html.includes('function ' + required + '('), 'Missing new KM feature: ' + required);
}


{
  assert.match(html, /id="empCode" value="" placeholder="নতুন আইডি অটো তৈরি হবে"/,
    'New employee ID field must start empty so auto-generation is used');
  assert.match(html, /let isSavingEmployee=false/,
    'Employee saves must prevent duplicate submissions');
  assert.match(html, /const areaName=input\('empAreaName'\)\.value\.trim\(\)\|\|\(e\?\.areaName\|\|''\)/,
    'Editing an employee must preserve the existing area when unchanged');
  assert.match(html, /const enteredRoutes=\[1,2,3,4,5,6\]\.map\(i=>input\('empRouteName'\+i\)\.value\.trim\(\)\)/,
    'Employee route fields must be read consistently');
  assert.match(html, /const routeAssignmentTouched=!!e&&\(input\('empAreaName'\)\.value\.trim\(\)!==String\(e\.areaName\|\|''\)\.trim\(\)\|\|enteredRoutes\.some\(\(value,index\)=>value!==String\(oldRoutes\[index\]\|\|''\)\.trim\(\)\)\)/,
    'ID-only edits must not require legacy route fields to be re-entered');
  assert.match(html, /empEmail\.readOnly=true/,
    'Existing Firebase Authentication email must not be changed through a login-index-only edit');
  assert.match(html, /let invoiceNo=existing\?\.invoiceNo\|\|''/,
    'Invoice number must be available to the linked-order branch');
  assert.match(html, /invoiceNo=nextInvoiceNo\(companyId\)/,
    'New invoice number must be assigned in the create branch');
  assert.match(html, /kmSetSelectOptions\(sel,html,routes\.includes\(prev\)\?prev:''\)/,
    'Employee route selector must preserve its selected value without rebuilding unchanged options');
  assert.match(html, /kmSetSelectOptions\(sel,html,bills\.some\(b=>String\(b\.id\)===previous\)\?previous:''\)/,
    'Return invoice selector must preserve its selected value');
  assert.match(html, /kmSetSelectOptions\(sel,html,items\.some\(i=>String\(i\.id\?\?i\.name\)===previous\)\?previous:''\)/,
    'Return product selector must preserve its selected value');
  assert.match(html, /profileWritten=false/,
    'Employee profile writes must be tracked for rollback after partial failures');
  assert.match(html, /Employee role\/profile rollback failed/,
    'Employee role and profile must be rolled back if a later login-index write fails');
  assert.match(html, /catch\(storageError\)\{console\.error\('KM slab history local save failed'/,
    'Slab finalization must not crash the app when device storage is full');
  assert.match(html, /orderStatus=order&&order\.status==='Billed'\?'Approved':\(order\?\.status\|\|'Approved'\)/,
    'Deleting an invoice must preserve Delivered status while allowing the linked order to be re-billed');
  assert.match(html, /delete order\.invoiceNo;delete order\.billedAt/,
    'Deleting an invoice must clear its linked order invoice reference');
  assert.match(html, /targetIndexSnap\.exists&&String\(targetIndexSnap\.data\(\)\.uid\|\|' '\)!==String\(authUid\|\|' '\)/,
    'Employee ID updates must not overwrite another Firebase account login index');

}

console.log('KM business calculation tests passed.');
