import { expect, test } from '@playwright/test';
import { safeApiPath } from '../src/lib/apiPath';

test('media paths reject ambiguous segments before normalization and leave query data intact', () => {
	for (const segment of ['.', '..', '%2E%2E', 'a%2fb', 'a%5Cb', 'a\\b', 'x#fragment']) {
		expect(safeApiPath('/api/v3/stream/local/' + segment)).toBe(false);
	}
	expect(safeApiPath('/api/v3/stream/local/01.flac?title=a%2Fb')).toBe(true);
	expect(safeApiPath('https://fixture.invalid/dn/api/v3/stream/local/01.flac')).toBe(true);
});
