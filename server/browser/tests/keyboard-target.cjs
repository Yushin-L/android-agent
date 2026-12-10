'use strict';
const assert = require('node:assert/strict');
const {NativeInput} = require('../native-input.cjs');

module.exports = async function keyboardTarget(context) {
  const target = await context.newPage();
  const other = await context.newPage();
  try {
    await target.setContent('<textarea></textarea>');
    await other.setContent('<textarea>other</textarea>');
    const input = new NativeInput(context);
    await target.bringToFront();
    await target.locator('textarea').focus();
    await other.bringToFront();
    await other.locator('textarea').focus();

    await input.text(target, '한글');
    await input.text(target, 'A');
    await input.text(target, 'b');
    assert.equal(await target.locator('textarea').inputValue(), '한글Ab');
    await input.key(target, 'Backspace');
    assert.equal(await target.locator('textarea').inputValue(), '한글A');
    assert.equal(await other.locator('textarea').inputValue(), 'other');
  } finally {
    await other.close();
    await target.close();
  }
};
