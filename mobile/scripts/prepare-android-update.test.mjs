import assert from 'node:assert/strict';
import test from 'node:test';
import { createHash } from 'node:crypto';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { verifyCandidate, verifyRun } from './verify-android-candidate.mjs';
import {
	checkPublishedVersion,
	publishedAsset,
	releaseFiles,
	stageRelease,
	releaseRepositories,
	signerFingerprint
} from './prepare-android-update.mjs';

test('only the verified APK signer identifies the distribution certificate', () => {
	const digest = 'ab'.repeat(32);
	const signer = 'Signer #1 certificate SHA-256 digest: ' + digest;
	assert.equal(signerFingerprint('Signer #1 certificate DN: CN=fixture\n' + signer), digest);
	assert.throws(() =>
		signerFingerprint('Source Stamp Signer certificate SHA-256 digest: ' + digest)
	);
	assert.throws(() => signerFingerprint(signer + '\n' + signer.replace('#1', '#2')));
});

test('both feeds participate through the final 1.0.0 release', () => {
	const both = ['phillip9933/OtoHari', 'phillip9933/DroppedNeedle'];
	for (const version of ['0.9.1', '0.10.0-beta.1', '1.0.0-beta.1', '1.0.0']) {
		assert.deepEqual(releaseRepositories(version), both);
	}
	for (const version of ['1.0.1-beta.1', '1.1.0', '2.0.0']) {
		assert.deepEqual(releaseRepositories(version), ['phillip9933/OtoHari']);
	}
	for (const version of ['not-a-version', '00.9.0', '1.0.1+build', '1.0.0-beta.01']) {
		assert.throws(() => releaseRepositories(version));
	}
});

test('a new release must upgrade the previous Android build code on each feed', () => {
	const source = 'phillip9933/DroppedNeedle';
	const previous = { code: 29, version: '0.9.0', digest: 'a'.repeat(64) };
	const next = { code: 30, version: '0.9.1', digest: 'b'.repeat(64) };
	checkPublishedVersion(next, previous, source);
	assert.throws(() => checkPublishedVersion(next, { ...previous, code: 30 }, source));
	assert.throws(() => checkPublishedVersion(next, { ...previous, code: 31 }, source));
});

test('a mirror retry can reuse only the original signed bytes for a published version', () => {
	const source = 'phillip9933/OtoHari';
	const published = { code: 30, version: '0.9.1', digest: 'a'.repeat(64) };
	checkPublishedVersion(published, published, source);
	assert.throws(() =>
		checkPublishedVersion({ ...published, digest: 'b'.repeat(64) }, published, source)
	);
});

test('signing provenance requires the approved GitHub main workflow and immutable commit', () => {
	const approved = 'a'.repeat(40);
	const repo = { full_name: 'phillip9933/OtoHari' };
	const run = {
		id: 42,
		workflow_id: 7,
		head_sha: approved,
		head_branch: 'main',
		event: 'workflow_dispatch',
		status: 'completed',
		conclusion: 'success',
		repository: repo,
		head_repository: repo
	};
	verifyRun(run, 7, approved, '42');
	for (const fields of [
		{ event: 'push' },
		{ head_branch: 'candidate' },
		{ head_sha: 'b'.repeat(40) },
		{ status: 'in_progress' },
		{ conclusion: 'failure' },
		{ workflow_id: 8 },
		{ head_repository: { full_name: 'another/OtoHari' } },
		{ id: 43 }
	])
		assert.throws(() => verifyRun({ ...run, ...fields }, 7, approved, '42'));
});

test('the candidate check binds the file bytes to the approved source', async () => {
	const dir = await mkdtemp(join(tmpdir(), 'otohari-provenance-test-'));
	const approved = 'a'.repeat(40);
	const apk = join(dir, 'app-release-unsigned.apk');
	const bytes = Buffer.from('fixture');
	try {
		await writeFile(apk, bytes);
		await writeFile(
			join(dir, 'signing-candidate.json'),
			JSON.stringify({
				commit: approved,
				sha256: createHash('sha256').update(bytes).digest('hex')
			})
		);
		assert.equal(await verifyCandidate(dir, approved), apk);
		await assert.rejects(verifyCandidate(dir, 'b'.repeat(40)));
		await writeFile(apk, 'different fixture');
		await assert.rejects(verifyCandidate(dir, approved));
	} finally {
		await rm(dir, { recursive: true, force: true });
	}
});

test('the published baseline recognizes either exact filename and rejects ambiguous releases', () => {
	const legacy = { name: 'droppedneedle-android-1.8.0.apk' };
	const current = { name: 'otohari-android-1.8.0.apk' };
	const checksum = { name: current.name + '.sha256' };
	for (const file of [legacy, current]) {
		assert.equal(publishedAsset('1.8.0', [file, checksum]), file);
		assert.equal(publishedAsset('1.8.1', [file]), undefined);
	}
	assert.throws(() => publishedAsset('1.8.0', [legacy, current]), /multiple APKs/);
});

test('one stable release bridges the filename change and remains repeatable', () => {
	const stable = { version: '1.8.0', asset: { name: 'droppedneedle-android-1.8.0.apk' } };
	const bridge = releaseFiles('1.8.1', stable);
	assert.equal(bridge.asset, 'droppedneedle-android-1.8.1.apk');
	assert.equal(bridge.label, 'otohari-android-1.8.1.apk');
	const next = { version: '1.8.1', asset: { name: bridge.asset } };
	assert.deepEqual(releaseFiles('1.8.1', next), bridge);
	for (const version of ['1.9.0-beta.1', '1.9.0']) {
		const file = `otohari-android-${version}.apk`;
		assert.deepEqual(releaseFiles(version, next), {
			asset: file,
			label: file,
			checksum: file + '.sha256'
		});
	}
	assert.equal(releaseFiles('1.0.0').checksum, 'droppedneedle-android-1.0.0.apk.sha256');
});

test('staging prepares a single APK and a checksum for the actual download name', async (t) => {
	const dir = await mkdtemp(join(tmpdir(), 'otohari-release-test-'));
	t.after(() => rm(dir, { recursive: true, force: true }));
	const apk = join(dir, 'signed.apk');
	await writeFile(apk, 'fixture');
	const digest = createHash('sha256').update('fixture').digest('hex');
	for (const [version, previous, prefix] of [
		['1.8.1', '1.8.0', 'droppedneedle'],
		['1.9.0', '1.8.1', 'otohari']
	]) {
		const out = join(dir, version);
		const stage = () => stageRelease(apk, out, { version, digest }, { version: previous });
		const { output, checksumPath, upload } = await stage();
		const name = `${prefix}-android-${version}.apk`;
		const label = `otohari-android-${version}.apk`;
		assert.deepEqual((await readdir(out)).sort(), [name, label + '.sha256']);
		assert.equal(await readFile(output, 'utf8'), 'fixture');
		assert.equal(upload, name === label ? output : output + '#' + label);
		assert.equal(await readFile(checksumPath, 'utf8'), digest + '  ' + name + '\n');
		await stage();
		await writeFile(checksumPath, 'conflict');
		await assert.rejects(stage, { code: 'EEXIST' });
		await writeFile(output, 'different bytes');
		await assert.rejects(stage, /Staged APK differs/);
	}
});
