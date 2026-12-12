import { registerPlugin } from '@capacitor/core';
import type {
	PlaybackBridge,
	PlaybackDelivery,
	PlayerAccess,
	PlayerTrack,
	PlayerState
} from '../player';
import type { Network, Profiles, TrackFades } from './streaming';
import type { SoundSettings } from './sound';
import type { EqualizerBridge } from './equalizer';

export type OutputDevice = { id: string; key: string; name: string; sonos?: boolean };
export type SonosRoom = {
	id: string;
	name: string;
	coordinator?: string;
	groupName: string;
	leaders: string[];
	members: number;
	volume?: number;
};
type OutputState = { destination: string; key?: string };
export type SignalOutput = {
	delivery?: PlaybackDelivery;
	id?: string;
	remote?: boolean;
	destination?: string;
	route?: 'speaker' | 'earpiece' | 'wired' | 'bluetooth' | 'usb' | 'hdmi';
	outputRate?: number;
	outputChannels?: number;
	outputPcm?: '8-bit' | '16-bit' | '24-bit' | '32-bit' | 'float';
	equalizer?: boolean;
	replayGain?: SoundSettings['replayGain'];
	speed?: number;
};
interface OutputBridge {
	outputState(): Promise<OutputState>;
	findCastOutputs(): Promise<{ devices: OutputDevice[] }>;
	findOutputs(): Promise<{ devices: OutputDevice[] }>;
	sonosRooms(): Promise<{ rooms: SonosRoom[] }>;
	setSonosGroup(options: { id: string; coordinator?: string }): Promise<void>;
	setSonosVolume(options: { id: string; volume: number }): Promise<void>;
	castTo(options: { id: string }): Promise<OutputState>;
	googleCast(options?: { id: string }): Promise<OutputState>;
	stopCasting(): Promise<OutputState>;
	castScreen(): Promise<void>;
}
export interface SongTransition {
	mode: 'inherit' | 'off' | 'custom';
	fadeInMs: number;
	fadeOutMs: number;
}
interface FadeBridge {
	songTransition(
		options: {
			serverUrl: string;
			userId: string;
			trackId: string;
		} & Partial<SongTransition>
	): Promise<SongTransition>;
	getTrackFade(): Promise<Partial<TrackFades> & { milliseconds?: number }>;
	setTrackFade(options: TrackFades): Promise<void>;
}
export const nativePlayer = registerPlugin<
	PlaybackBridge &
		EqualizerBridge &
		OutputBridge &
		FadeBridge & {
			deckFeedback(options: { strength: 'soft' | 'firm'; kind: 'key' | 'dial' }): Promise<void>;
			signalPath(): Promise<SignalOutput>;
			playbackLevels(options: {
				active: boolean;
				spectrum?: boolean;
			}): Promise<{ left?: number; right?: number; bands?: number[] }>;
			readSmartQueuePage(
				options: PlayerAccess & { snapshot: string; start: number; total: number }
			): Promise<{ tracks: PlayerTrack[] }>;
			discardSmartQueue(options: PlayerAccess & { snapshot: string }): Promise<void>;
			storeSmartPage(
				options: PlayerAccess & {
					snapshot: string;
					start: number;
					total: number;
					tracks: PlayerTrack[];
				}
			): Promise<void>;
			widgetAction(options: {
				url: string;
				serverUrl: string;
				userId: string;
			}): Promise<{ opened: boolean }>;
			shuffleSelection(options: {
				serverUrl: string;
				userId: string;
				ids: string[];
				serverOrder: boolean;
			}): Promise<{ indices: number[] }>;
			soundSettings(options: Partial<SoundSettings>): Promise<SoundSettings>;
			restore(access: PlayerAccess & { profiles: Profiles }): Promise<PlayerState>;
			getStreamNetwork(): Promise<{ network: Network }>;
			setStreamProfiles(
				options: Pick<PlayerAccess, 'serverUrl' | 'userId'> & Profiles
			): Promise<void>;
		}
>('DNPlayer');
// A failed cleanup must never replace the original playback error.
export async function withSmartQueueStage<T>(
	access: PlayerAccess,
	snapshot: string | undefined,
	run: () => Promise<T>
) {
	try {
		return await run();
	} catch (error) {
		if (snapshot) await nativePlayer.discardSmartQueue({ ...access, snapshot }).catch(() => {});
		throw error;
	}
}

export const nativeOutput: OutputBridge = nativePlayer;
export const nativeFades: FadeBridge = nativePlayer;
export const airplay = registerPlugin<{ choose(labels: { current: string; choose: string; hint: string }): Promise<void> }>('DNOutputs');
