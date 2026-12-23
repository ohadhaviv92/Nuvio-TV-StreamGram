'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {createRequire} = require('node:module');

const serverDir = path.resolve(__dirname, '../build/streamgram-tv/generated/assets/streamgram/server');
const load = createRequire(path.join(serverDir, 'package.json'));
const {VerifyCodeDto} = load('./dist/modules/auth/dto/verify-code.dto.js');
const {validate} = load('class-validator');

async function validateCode(code) {
  const dto = Object.assign(new VerifyCodeDto(), {phone: '+14155552671', code});
  return validate(dto);
}

test('VerifyCodeDto accepts 5-digit and 6-digit Telegram verification codes', async () => {
  assert.deepEqual(await validateCode('12345'), []);
  assert.deepEqual(await validateCode('123456'), []);
});

test('VerifyCodeDto rejects codes outside 5-6 digits or with non-digit characters', async () => {
  for (const invalid of ['', '1234', '1234567', '1234a', '12345a']) {
    const errors = await validateCode(invalid);
    assert.ok(errors.some(e => e.property === 'code'), `Expected validation error for "${invalid}"`);
  }
});

test('staged auth.js input allows 5-digit and 6-digit codes and defaults to phoneMode', () => {
  const authJs = fs.readFileSync(path.join(serverDir, 'public/js/auth.js'), 'utf8');
  assert.match(authJs, /id="code"[^>]*pattern="\[0-9\]\{5,6\}"[^>]*maxlength="6"/);
  assert.ok(authJs.includes('\n  phoneMode();'));
});
