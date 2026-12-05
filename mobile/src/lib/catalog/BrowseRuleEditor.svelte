<script lang="ts">
	import { untrack } from 'svelte';
	import { Plus, X } from '@lucide/svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { uiText, tr } from '../i18n';
	import type { Category } from './libraryBrowse';
	import {
		categoryFields,
		fieldLabel,
		numericField,
		operatorLabel,
		ruleOperators,
		type BrowseRule,
		type BrowseRules
	} from './browseRules';
	let {
		category,
		value,
		apply
	}: { category: Category; value?: BrowseRules; apply: (rules?: BrowseRules) => void } = $props();
	let draft = $state<BrowseRules>(
		untrack(() =>
			value
				? { match: value.match, rules: value.rules.map((r) => ({ ...r })) }
				: { match: 'all', rules: [] }
		)
	);
	const valid = $derived(
		draft.rules.every(
			(r) =>
				r.value.trim() &&
				(!numericField(r.field) || (/^\d+$/.test(r.value) && Number.isSafeInteger(Number(r.value))))
		)
	);
	const dirty = $derived(
		JSON.stringify(draft) !== JSON.stringify(value ?? { match: 'all', rules: [] })
	);
	function setField(rule: BrowseRule, field: BrowseRule['field']) {
		Object.assign(rule, { field, op: ruleOperators(field)[0], value: '' });
	}
</script>

<fieldset>
	<legend>{tr('Smart filters', 'スマートフィルター')}</legend>
	{#if draft.rules.length > 1}
		<label
			>{tr('Match rules', '条件の組み合わせ')}
			<InlineChoice selected={draft.match}
				><select bind:value={draft.match}>
					<option value="all">{tr('Match all of these', 'すべての条件に一致')}</option>
					<option value="any">{tr('Match any of these', 'いずれかの条件に一致')}</option>
				</select></InlineChoice
			>
		</label>
	{/if}
	{#each draft.rules as rule, i (rule)}
		<div class="rule">
			<label
				>{uiText('Field')}<InlineChoice selected={rule.field}
					><select
						value={rule.field}
						onchange={(e) => setField(rule, e.currentTarget.value as BrowseRule['field'])}
					>
						{#each categoryFields[category] as field (field)}<option value={field}
								>{fieldLabel(field)}</option
							>{/each}
					</select></InlineChoice
				></label
			>
			<label
				>{uiText('Condition')}<InlineChoice selected={rule.op}
					><select bind:value={rule.op}>
						{#each ruleOperators(rule.field) as op (op)}<option value={op}
								>{operatorLabel(op)}</option
							>{/each}
					</select></InlineChoice
				></label
			>
			<label
				>{uiText('Value')}<input
					bind:value={rule.value}
					maxlength="150"
					inputmode={numericField(rule.field) ? 'numeric' : 'text'}
				/></label
			>
			<button
				class="icon-button"
				aria-label={tr('Remove rule', '条件を削除')}
				onclick={() => draft.rules.splice(i, 1)}><X size={17} /></button
			>
		</div>
	{/each}
	<div class="actions">
		<button
			class="secondary"
			onclick={() => draft.rules.push({ field: 'title', op: 'contains', value: '' })}
			><Plus size={16} />{tr('Add rule', '条件を追加')}</button
		>
		{#if dirty}<button
				class="primary"
				disabled={!valid}
				onclick={() =>
					apply(
						draft.rules.length
							? {
									match: draft.match,
									rules: draft.rules.map((r) => ({ ...r, value: r.value.trim() }))
								}
							: undefined
					)}>{uiText('Apply')}</button
			>{/if}
	</div>
</fieldset>

<style>
	fieldset {
		min-width: 0;
		margin: 0;
		padding: 0.55rem 0 0;
		border: 0;
		border-top: 1px solid var(--line);
	}
	legend {
		font-weight: 600;
		padding-inline-end: 0.5rem;
	}
	.rule {
		display: grid;
		grid-template-columns: 1fr 1fr auto;
		align-items: end;
		gap: 0.4rem;
		padding-block: 0.5rem;
		border-bottom: 1px solid var(--line);
	}
	label {
		display: grid;
		gap: 0.15rem;
		min-width: 0;
		font-size: 0.85rem;
	}
	.rule label:nth-child(3) {
		grid-column: 1 / 3;
	}
	.rule > button {
		grid-column: 3;
		grid-row: 2;
	}
	input {
		width: 100%;
		min-width: 0;
	}
	.actions {
		display: flex;
		gap: 0.5rem;
		flex-wrap: wrap;
		margin-top: 0.5rem;
	}
</style>
