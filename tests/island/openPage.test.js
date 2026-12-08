import assert from 'node:assert/strict';
import {test} from 'node:test';

import {parseOpen} from '../../control/build/openPage.js';

const pages = ['home', 'look', 'search'];

test('a page the panel has, with a search typed in; anything else is refused', () => {
    assert.deepEqual(parseOpen('{"page":"look","query":"blur"}', pages), {page: 'look', query: 'blur'});
    assert.deepEqual(parseOpen('{"page":"search"}', pages), {page: 'search', query: ''});
    assert.equal(parseOpen('{"page":"nope"}', pages), null);
    assert.equal(parseOpen('not json', pages), null);
    assert.equal(parseOpen('{"query":"x"}', pages), null);
    assert.equal(parseOpen('{"page":5}', pages), null);
    assert.equal(parseOpen('null', pages), null);
});

test('the query is cut to 120 characters and must be text', () => {
    assert.equal(parseOpen(JSON.stringify({page: 'look', query: 'x'.repeat(500)}), pages).query.length, 120);
    assert.equal(parseOpen('{"page":"look","query":{"a":1}}', pages).query, '');
});
