// What can be made of a file on the Shelf, in words.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {choices, making} from '../../shell/island/build/src/convertRules.js';

test('what island-daemon offers becomes buttons, the sizes apart', () => {
    assert.deepEqual(choices('["pdf","jpg","500000","2000000"]'), {
        buttons: [{what: 'pdf', label: 'To PDF'}, {what: 'jpg', label: 'To JPG'}],
        sizes: [{what: '500000', label: '500 KB'}, {what: '2000000', label: '2 MB'}],
    });
    assert.deepEqual(choices('["join-3"]').buttons, [{what: 'join-3', label: 'Join 3 PDFs'}]);
});

test('nothing offered, by an older island-daemon or for such a file, and nothing unknown shown', () => {
    for (const offers of [undefined, null, '[]', '["mp4"]'])
        assert.deepEqual(choices(offers), {buttons: [], sizes: []});
});

test('it says what is being made', () => {
    assert.equal(making('a.docx', 'pdf'), 'Making a PDF of a.docx…');
    assert.equal(making('a.png', '500000'), 'Making a.png smaller…');
    assert.equal(making('a.pdf', 'join-3'), 'Joining the PDFs…');
});
