import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
	constants,
	copyFileSync,
	createReadStream,
	createWriteStream,
	mkdirSync,
	mkdtempSync,
	readFileSync,
	readdirSync,
	rmSync,
	statSync,
	writeFileSync
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { downloadCandidate } from './verify-android-candidate.mjs';

const maxBytes = 512 * 1024 * 1024;
const canonical = 'phillip9933/OtoHari';
const legacy = 'phillip9933/DroppedNeedle';

export function releaseRepositories(version) {
	const match =
		/^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*))?$/.exec(
			version
		);
	if (
		!match ||
		version.length > 128 ||
		match.slice(1, 4).some((part) => part.length > 18) ||
		match[4]?.split('.').some((part) => /^0\d+$/.test(part))
	)
		throw Error('Expected an Android release version such as 1.0.0-beta.1.');
	const [, major, minor, patch] = match;
	const bridge = major === '0' || (major === '1' && minor === '0' && patch === '0');
	return bridge ? [canonical, legacy] : [canonical];
}

async function sha256(file) {
	const hash = createHash('sha256');
	for await (const chunk of createReadStream(file)) hash.update(chunk);
	return hash.digest('hex');
}

export function signerFingerprint(verification) {
	const signers = [
		...verification.matchAll(/^Signer #\d+ certificate SHA-256 digest:\s*([0-9a-f]{64})\s*$/gim)
	];
	if (signers.length !== 1) throw Error('Expected one APK signing certificate.');
	return signers[0][1].toLowerCase();
}

function inspect(apk, tools, expectedSigner, version) {
	if (statSync(apk).size > maxBytes) throw Error('The updater accepts APKs up to 512 MiB.');
	const output = execFileSync(
		'java',
		['-jar', join(tools, 'lib', 'apksigner.jar'), 'verify', '--print-certs', apk],
		{ encoding: 'utf8' }
	);
	if (signerFingerprint(output) !== expectedSigner)
		throw Error('The APK signing certificate differs from the trusted release certificate.');
	const badging = execFileSync(
		join(tools, process.platform === 'win32' ? 'aapt.exe' : 'aapt'),
		['dump', 'badging', apk],
		{ encoding: 'utf8' }
	);
	const pkg = badging.split('\n').find((line) => line.startsWith('package:')) ?? '';
	if (
		!pkg.includes(" name='app.droppedneedle.mobile'") ||
		!pkg.includes(` versionName='${version}'`)
	)
		throw Error(`Expected app.droppedneedle.mobile version ${version}.`);
	const code = Number(/ versionCode='([1-9]\d*)'/.exec(pkg)?.[1]);
	if (!Number.isSafeInteger(code) || / split=/.test(pkg) || /^uses-split:/m.test(badging))
		throw Error('Choose the standalone APK with a positive version code.');
	if (/^application-debuggable(?:\s|$)/m.test(badging))
		throw Error('The APK is debuggable. Choose the signed release build.');
	return code;
}

export function checkPublishedVersion(candidate, previous, repository) {
	if (candidate.version === previous.version) {
		if (candidate.digest !== previous.digest)
			throw Error(
				`Version ${candidate.version} already has a different signed APK on ${repository}.`
			);
		return;
	}
	if (candidate.code <= previous.code)
		throw Error(`Increase the version code above Android build ${previous.code} on ${repository}.`);
}

const apkName = (version) => `otohari-android-${version}.apk`;
const oldApkName = (version) => `droppedneedle-android-${version}.apk`;

export function publishedAsset(version, assets) {
	const apks = assets.filter((item) => /\.apk$/i.test(item.name));
	const asset = apks.find((item) => [apkName(version), oldApkName(version)].includes(item.name));
	if (asset && apks.length !== 1)
		throw Error(`Android ${version} has multiple APKs. The updater requires exactly one.`);
	return asset;
}

export function releaseFiles(version, stable) {
	const mirrored = releaseRepositories(version).includes(legacy);
	const label = mirrored ? oldApkName(version) : apkName(version);
	// 1.8.0 only recognizes one exact APK name. The first stable successor
	// carries the new updater. Keep its original filename on retries, too.
	const bridge = !version.includes('-') && stable?.version === '1.8.0';
	const asset =
		stable?.version === version ? stable.asset.name : bridge ? oldApkName(version) : label;
	return { asset, label, checksum: label + '.sha256' };
}

export async function stageRelease(apk, directory, candidate, stable) {
	const { asset, label, checksum } = releaseFiles(candidate.version, stable);
	mkdirSync(directory, { recursive: true });
	const output = resolve(directory, asset);
	if (apk !== output) {
		try {
			copyFileSync(apk, output, constants.COPYFILE_EXCL);
		} catch (error) {
			if (error.code !== 'EEXIST') throw error;
		}
	}
	if ((await sha256(output)) !== candidate.digest)
		throw Error('Staged APK differs from the verified release.');
	const checksumPath = resolve(directory, checksum);
	const line = `${candidate.digest}  ${asset}\n`;
	try {
		writeFileSync(checksumPath, line, { flag: 'wx' });
	} catch (error) {
		if (error.code !== 'EEXIST' || readFileSync(checksumPath, 'utf8') !== line) throw error;
	}
	return { output, checksumPath, upload: asset === label ? output : `${output}#${label}` };
}

async function latestPublished(repository) {
	let latest, stable;
	for (let page = 1; ; page++) {
		const response = await fetch(
			`https://api.github.com/repos/${repository}/releases?per_page=100&page=${page}`,
			{
				headers: { Accept: 'application/vnd.github+json' },
				signal: AbortSignal.timeout(30_000)
			}
		);
		if (!response.ok)
			throw Error(
				`Could not check published Android releases on ${repository} (HTTP ${response.status}).`
			);
		const releases = await response.json();
		for (const release of releases) {
			if (release.draft || !release.published_at || !release.tag_name.startsWith('android-v'))
				continue;
			const version = release.tag_name.slice('android-v'.length);
			const asset = publishedAsset(version, release.assets);
			if (!asset) continue;
			const entry = { version, date: release.published_at, asset };
			if (!latest || entry.date > latest.date) latest = entry;
			if (!release.prerelease && !version.includes('-') && (!stable || entry.date > stable.date))
				stable = entry;
		}
		if (releases.length < 100) return { latest, stable };
	}
}

async function publishedApk(repository, tools, signer) {
	const { latest, stable } = await latestPublished(repository);
	if (!latest) return;
	const { version, asset } = latest;
	const expected = `https://github.com/${repository}/releases/download/${encodeURIComponent('android-v' + version)}/${encodeURIComponent(asset.name)}`;
	if (
		asset.browser_download_url !== expected ||
		!Number.isSafeInteger(asset.size) ||
		asset.size <= 0 ||
		asset.size > maxBytes
	)
		throw Error('The previous Android release has invalid APK metadata.');
	const folder = mkdtempSync(join(tmpdir(), 'dn-android-baseline-'));
	try {
		const previous = join(folder, 'previous.apk');
		const response = await fetch(expected, { signal: AbortSignal.timeout(180_000) });
		if (!response.ok || !response.body)
			throw Error('Could not download the prior public Android release.');
		let received = 0;
		await pipeline(
			response.body,
			async function* (source) {
				for await (const chunk of source) {
					received += chunk.length;
					if (received > asset.size) throw Error('The prior APK exceeded its published size.');
					yield chunk;
				}
			},
			createWriteStream(previous, { flags: 'wx' })
		);
		if (received !== asset.size) throw Error('The prior APK was incomplete.');
		return {
			version,
			code: inspect(previous, tools, signer, version),
			digest: await sha256(previous),
			stable
		};
	} finally {
		rmSync(folder, { recursive: true, force: true });
	}
}

async function prepare(input, directory) {
	if (!input || !directory || process.argv.length !== 4)
		throw Error('Usage: pnpm android:prepare-update <signed APK> <output directory>');
	const signer = (process.env.DN_ANDROID_RELEASE_CERT_SHA256 ?? '')
		.replaceAll(':', '')
		.trim()
		.toLowerCase();
	if (!/^[a-f0-9]{64}$/.test(signer))
		throw Error(
			'Set DN_ANDROID_RELEASE_CERT_SHA256 to the trusted public distribution certificate fingerprint.'
		);
	const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
	if (!sdk) throw Error('Set ANDROID_HOME to your Android SDK directory.');
	const toolsRoot = join(sdk, 'build-tools');
	const toolsVersion = readdirSync(toolsRoot)
		.filter((name) => /^\d+\.\d+\.\d+$/.test(name))
		.sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))[0];
	if (!toolsVersion) throw Error('Install Android SDK Build Tools first.');
	const tools = join(toolsRoot, toolsVersion);
	const apk = resolve(input);
	const { version } = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
	const gradle = readFileSync(new URL('../android/app/build.gradle', import.meta.url), 'utf8');
	const configured = Number(/^\s*versionCode\s+([1-9]\d*)\s*$/m.exec(gradle)?.[1]);
	const code = inspect(apk, tools, signer, version);
	if (code !== configured)
		throw Error('The APK version code must match mobile/android/app/build.gradle.');
	const approvedCommit = process.env.DN_ANDROID_RELEASE_COMMIT;
	const runId = process.env.DN_ANDROID_RELEASE_RUN_ID;
	if (!approvedCommit || !runId)
		throw Error(
			'Set DN_ANDROID_RELEASE_COMMIT and DN_ANDROID_RELEASE_RUN_ID to the approved signing run.'
		);
	const verified = mkdtempSync(join(tmpdir(), 'otohari-provenance-'));
	try {
		const unsigned = await downloadCandidate(
			runId,
			approvedCommit,
			verified,
			'android-v' + version
		);
		execFileSync(
			'python3',
			[fileURLToPath(new URL('./verify-android-payload.py', import.meta.url)), unsigned, apk],
			{ stdio: 'inherit' }
		);
	} finally {
		rmSync(verified, { recursive: true, force: true });
	}
	const candidate = { version, code, digest: await sha256(apk) };
	const destinations = releaseRepositories(version);
	let stable;
	for (const repository of destinations) {
		const previous = await publishedApk(repository, tools, signer);
		if (previous) checkPublishedVersion(candidate, previous, repository);
		if (repository === canonical) stable = previous?.stable;
	}
	const { output, checksumPath, upload } = await stageRelease(apk, directory, candidate, stable);
	console.log(
		`GitHub tag: android-v${version}\nRelease asset: ${output}\nSHA-256: ${candidate.digest}\nGitHub CLI file arguments: "${upload}" "${checksumPath}"\nPublish to: ${destinations.join(', ')}`
	);
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
	try {
		await prepare(process.argv[2], process.argv[3]);
	} catch (error) {
		console.error(error.message);
		process.exitCode = 1;
	}
}
