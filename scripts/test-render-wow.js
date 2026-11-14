/**
 * Unit tests for the WoW Forever character screen helpers in render-wow.js.
 * Run: node --test scripts/test-render-wow.js
 */
const test = require('node:test');
const assert = require('node:assert');
const { withRolls, cleanTooltip } = require('./render-wow.js');

const BANDIT = '<!--nstart--><b class="q2">Bandit Cinch</b><!--nend--><br><span>43 Armor</span><br>'
  + '<!--re--><span class="q2">&lt;Random enchantment&gt;</span><!--rs--><!--e--><!--ps--><br>Durability 25 / 25';

test('random-suffix items get the real name and rolled stats from Blizzard', () => {
  const h = withRolls(BANDIT, { name: 'Bandit Cinch of Power', stats: ['+8 Attack Power'], enchants: [] });
  assert.ok(h.includes('<b class="q2">Bandit Cinch of Power</b>'));
  assert.ok(h.includes('<span class="q2">+8 Attack Power</span>'));
  assert.ok(!h.includes('Random enchantment'));
});

test('permanent enchants are added in green; plain items keep their Wowhead text', () => {
  const plain = '<!--nstart--><b class="q2">Cape</b><!--nend--><br>+5 Stamina<!--e--><!--ps-->';
  const h = withRolls(plain, { name: 'Cape', stats: ['+5 Stamina'], enchants: ['Enchanted: Armor +20'] });
  assert.ok(h.includes('<!--e--><br><span class="q2">Enchanted: Armor +20</span><!--ps-->'));
  assert.strictEqual((h.match(/\+5 Stamina/g) || []).length, 1, 'base stats not duplicated');
  assert.strictEqual(withRolls(BANDIT, { stats: [] }), BANDIT, 'no Blizzard stats, left as is');
});

test('cleanTooltip drops durability', () => {
  assert.ok(!cleanTooltip(BANDIT).includes('Durability'));
});
