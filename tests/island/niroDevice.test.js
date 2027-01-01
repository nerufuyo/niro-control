// What the Niro Devices page says of a phone, and what a Niro board's buttons do.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {buttonCommand, fileProgress, fileTargets, noteLine, phoneMedia, phoneStatus, phoneSystem, phoneWatch} from '../../shell/island/build/src/niroDeviceRules.js';

const phone = {connected: true, android: '15', media: null,
    status: {battery: 96, charging: true, wifi: true, network: '5G', signal: 3, temp: 34, ram: [2100, 7500], storage: [41200, 128000]}};

test('a phone away says so, whatever it last said', () => {
    assert.equal(phoneStatus({...phone, connected: false}), 'Offline');
    assert.equal(phoneSystem({...phone, connected: false}), '');
});

test('a phone here says its battery, network and system', () => {
    assert.equal(phoneStatus(phone), 'Online · 96% charging · Wi-Fi · Signal 3/4');
    assert.equal(phoneSystem(phone), 'Android 15 · 34 °C · RAM 2.1 of 7.5 GB free · Storage 41 of 128 GB free');
});

test('off Wi-Fi it names the network, if the phone may tell', () => {
    const status = {battery: 5, charging: false, wifi: false, network: '5G', signal: null};
    assert.equal(phoneStatus({...phone, status}), 'Online · 5% · 5G');
    assert.equal(phoneStatus({...phone, status: {...status, network: null, signal: 0}}), 'Online · 5% · Mobile data · Signal 0/4');
});

test('what a phone did not say is left out', () => {
    assert.equal(phoneStatus({connected: true, status: null}), 'Online');
    assert.equal(phoneSystem({connected: true, status: null}), '');
    // A phone app from before these.
    assert.equal(phoneSystem({connected: true, android: null, status: {battery: 50, temp: null, ram: null, storage: null}}), '');
});

test('a watch shows while its phone is here, with a battery if it told one', () => {
    const at = watch => ({...phone, name: 'POCO', status: {watch}});
    assert.deepEqual(phoneWatch(at({name: 'Band', connected: true, battery: 80})), {name: 'Band', online: true, status: 'Connected to POCO · 80%'});
    assert.deepEqual(phoneWatch(at({name: 'Band', connected: false})), {name: 'Band', online: false, status: 'Not connected'});
    assert.equal(phoneWatch(phone), null);
    assert.equal(phoneWatch({...at({name: 'Band', connected: true}), connected: false}), null);
});

test('what it plays and shows fits a line', () => {
    assert.equal(phoneMedia(phone), '');
    assert.equal(phoneMedia({media: {title: 'Song', artist: ''}}), 'Song');
    assert.equal(phoneMedia({media: {title: 'Song', artist: 'Band'}}), 'Song · Band');
    assert.equal(noteLine({app: 'Chat', title: 'Budi', text: 'See you\n\nthere'}), 'Chat · Budi: See you there');
    assert.equal(noteLine({app: 'Chat', title: '', text: 'Hi'}), 'Chat · Hi');
});

test('the buttons of a Niro board play, skip and time', () => {
    assert.deepEqual(buttonCommand(1, 'press', false), {service: 'media', method: 'PlayPause'});
    assert.deepEqual(buttonCommand(2, 'press', false), {service: 'media', method: 'Next'});
    assert.deepEqual(buttonCommand(1, 'long', false), {service: 'pomodoro', method: 'Start'});
    assert.deepEqual(buttonCommand(1, 'long', true), {service: 'pomodoro', method: 'Pause'});
    assert.deepEqual(buttonCommand(2, 'long', false), {service: 'media', method: 'Previous'});
    // UP is for talking, and a release or a stranger means nothing.
    assert.equal(buttonCommand(0, 'press', false), null);
    assert.equal(buttonCommand(1, 'release', false), null);
    assert.equal(buttonCommand(9, 'long', false), null);
});

const mine = more => ({id: 'p1', name: 'POCO', owner: true, connected: true, files: true, sending: null, status: {battery: 80}, ...more});

test('a file can go to each of your phones that is here, never to a guest', () => {
    const {targets} = fileTargets([mine({}), mine({id: 'p2', name: 'Redmi'}), mine({id: 'g', name: 'Guest', owner: false}), mine({id: 'p3', connected: false})]);
    assert.deepEqual(targets, [{id: 'p1', name: 'POCO'}, {id: 'p2', name: 'Redmi'}]);
});

test('two phones named alike are told apart by their battery', () => {
    const {targets} = fileTargets([mine({}), mine({id: 'p2', status: {battery: 41}})]);
    assert.deepEqual(targets.map(t => t.name), ['POCO · 80%', 'POCO · 41%']);
});

test('with no phone to send to it says why', () => {
    for (const phones of [undefined, [], [mine({owner: false})]])
        assert.match(fileTargets(phones).why, /^Add your phone/);
    assert.equal(fileTargets([mine({connected: false})]).why, 'POCO isn’t connected');
    assert.equal(fileTargets([mine({files: false})]).why, 'Update Niro Control on POCO to send it files');
});

test('how far a file is, while one is on its way', () => {
    assert.ok(!fileProgress([mine({})]) && !fileProgress(undefined));
    assert.equal(fileProgress([mine({}), mine({sending: {name: 'a.pdf', percent: 45}})]), 'Sending a.pdf to POCO · 45%');
});
