import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
	copyFileSync,
	createReadStream,
	mkdirSync,
	mkdtempSync,
	readFileSync,
	rmSync,
	writeFileSync,
	constants
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const repo = 'phillip9933/OtoHari';
const workflow = 'mobile-android.yml';
const apkName = 'app-release-unsigned.apk';
const manifestName = 'signing-candidate.json';
const commitPattern = /^[a-f0-9]{40}$/;

async function digest(file) {
	const hash = createHash('sha256');
	for await (const chunk of createReadStream(file)) hash.update(chunk);
	return hash.digest('hex');
}

export function verifyRun(run, workflowId, approvedSha, runId) {
	if (
		!commitPattern.test(approvedSha) ||
		String(run.id) !== runId ||
		!Number.isSafeInteger(workflowId) ||
		run.workflow_id !== workflowId ||
		run.head_sha !== approvedSha ||
		run.head_branch !== 'main' ||
		run.event !== 'workflow_dispatch' ||
		run.status !== 'completed' ||
		run.conclusion !== 'success' ||
		run.repository?.full_name?.toLowerCase() !== repo.toLowerCase() ||
		run.head_repository?.full_name?.toLowerCase() !== repo.toLowerCase()
	)
		throw Error(
			'The signing candidate must come from the approved main commit and its successful manual workflow run.'
		);
}

export async function verifyCandidate(directory, approvedSha) {
	const candidate = JSON.parse(readFileSync(join(directory, manifestName), 'utf8'));
	const apk = join(directory, apkName);
	if (
		!commitPattern.test(approvedSha) ||
		candidate.commit !== approvedSha ||
		candidate.sha256 !== (await digest(apk))
	)
		throw Error('The unsigned APK does not match its approved commit and digest.');
	return apk;
}

export async function downloadCandidate(runId, approvedSha, directory, releaseTag) {
	if (!/^[1-9][0-9]{0,15}$/.test(runId) || !commitPattern.test(approvedSha))
		throw Error('Provide the workflow run ID and full SHA approved by the release maintainer.');
	const api = (path) =>
		JSON.parse(
			execFileSync('gh', ['api', '--hostname', 'github.com', 'repos/' + repo + '/' + path], {
				encoding: 'utf8'
			})
		);
	const run = api('actions/runs/' + runId);
	verifyRun(run, api('actions/workflows/' + workflow).id, approvedSha, runId);
	if (api('branches/main').protected !== true)
		throw Error('Enable branch protection for main before signing an Android release.');
	if (releaseTag) {
		let target = api('git/ref/tags/' + encodeURIComponent(releaseTag)).object;
		// GitHub returns the tag object SHA for an annotated release tag.
		for (let i = 0; target?.type === 'tag' && i < 4; i++) {
			if (!commitPattern.test(target.sha)) throw Error('Invalid Android release tag.');
			target = api('git/tags/' + target.sha).object;
		}
		if (target?.type !== 'commit' || target.sha !== approvedSha)
			throw Error('The Android release tag must point to the same approved commit.');
	}
	const scratch = mkdtempSync(join(tmpdir(), 'otohari-candidate-'));
	try {
		execFileSync(
			'gh',
			[
				'run',
				'download',
				runId,
				'--repo',
				'github.com/' + repo,
				'--name',
				'android-signing-' + approvedSha,
				'--dir',
				scratch
			],
			{ stdio: 'inherit' }
		);
		const verified = await verifyCandidate(scratch, approvedSha);
		mkdirSync(directory, { recursive: true });
		const output = join(directory, apkName);
		copyFileSync(verified, output, constants.COPYFILE_EXCL);
		console.log(
			'Verified APK for ' + approvedSha + ' (SHA-256 ' + (await digest(output)) + '): ' + output
		);
		return output;
	} finally {
		rmSync(scratch, { recursive: true, force: true });
	}
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
	try {
		const [first, second, third] = process.argv.slice(2);
		if (first === '--manifest') {
			if (!commitPattern.test(third)) throw Error('The build did not provide a signing commit.');
			const sha256 = await digest(join(second, apkName));
			writeFileSync(join(second, manifestName), JSON.stringify({ commit: third, sha256 }) + '\n', {
				flag: 'wx'
			});
		} else if (first && second && third) {
			await downloadCandidate(first, second, resolve(third));
		} else {
			throw Error(
				'Usage: node scripts/verify-android-candidate.mjs RUN_ID APPROVED_COMMIT OUTPUT_DIRECTORY'
			);
		}
	} catch (error) {
		console.error(error.message);
		process.exitCode = 1;
	}
}
