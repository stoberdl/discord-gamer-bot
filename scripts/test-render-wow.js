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

test('talent trees: typo positions fixed, ranks drawn, picked talents spelled out', () => {
  const { fixTree, talentHtml, talentSplit } = require('./render-wow.js');
  const tr = fixTree({ name: 'Survival', spent: 0, nodes: [
    { id: 1, row: 1, col: 15, rank: 0, max: 5 }, { id: 2, row: 7, col: 170, rank: 0, max: 5 },
    { id: 3, row: 63, col: 17, rank: 0, max: 5 }, { id: 4, row: 2, col: 14, rank: 0, max: 1 }] });
  assert.deepStrictEqual(tr.nodes.map(n => [n.row, n.col]), [[1, 2], [7, 4], [6, 4], [2, 1]]);
  const c = { name: 'Purr', cls: 'Druid', level: 27, talent_trees: [
    { name: 'Balance', spent: 0, nodes: [{ id: 1, row: 1, col: 1, name: 'Starlight', rank: 0, max: 5, desc: 'd0', locked_by: [] }] },
    { name: 'Feral Combat', spent: 17, nodes: [
      { id: 2, row: 1, col: 7, name: 'Ferocity', rank: 5, max: 5, desc: 'Costs 5 less', locked_by: [] },
      { id: 3, row: 1, col: 8, name: 'Furor', rank: 3, max: 5, desc: 'Furor 3', next: 'Furor 4', locked_by: [] }] },
    { name: 'Restoration', spent: 0, nodes: [{ id: 4, row: 1, col: 14, name: 'Heal', rank: 0, max: 1, desc: 'h', locked_by: [] }] }] };
  assert.strictEqual(talentSplit(c).text, '0/17/0');
  assert.strictEqual(talentSplit(c).free, 1);
  const html = talentHtml(c, 'owner', {});
  assert.ok(html.includes('class="tc max"') && html.includes('>5/5<'), 'maxed talent in gold');
  assert.ok(html.includes('class="tc part"') && html.includes('>3/5<'), 'partly ranked in green');
  assert.ok(html.includes('Ferocity <span class="mx">5/5</span>'));
  assert.ok(html.includes('Next rank: Furor 4'));
  assert.ok(html.includes('1 unspent'));
  assert.ok(html.includes('No points in this tree.'));
});
