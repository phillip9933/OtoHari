<script lang="ts">
	import { untrack } from 'svelte';
	import { Plus, X, Pencil, FolderPlus } from '@lucide/svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { uiText } from '../i18n';
	import type { Category } from './libraryBrowse';
	import {
		browseRuleLabel,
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
		untrack(() => (value ? $state.snapshot(value) : { match: 'all', rules: [] }))
	);
	const matchModes = ['all', 'any'] as const;
	let editing = $state.raw<BrowseRule>();
	function validNode(node: BrowseRule | BrowseRules): boolean {
		if ('rules' in node) return node.rules.length > 0 && node.rules.every(validNode);
		const text = node.value.trim();
		return (
			!!text &&
			(!numericField(node.field) || (/^\d+$/.test(text) && Number.isSafeInteger(Number(text))))
		);
	}
	const valid = $derived(draft.rules.every(validNode));
	const dirty = $derived(
		JSON.stringify(draft) !== JSON.stringify(value ?? { match: 'all', rules: [] })
	);
	function addRule(group: BrowseRules) {
		const rule: BrowseRule = { field: 'title', op: 'contains', value: '' };
		group.rules.push(rule);
		editing = group.rules[group.rules.length - 1] as BrowseRule;
	}
	function addGroup(parent: BrowseRules) {
		parent.rules.push({ match: 'any', rules: [] });
		addRule(parent.rules[parent.rules.length - 1] as BrowseRules);
	}
	function setField(rule: BrowseRule, field: BrowseRule['field']) {
		Object.assign(rule, { field, op: ruleOperators(field)[0], value: '' });
	}
</script>

{#snippet ruleGroup(group: BrowseRules, depth: number)}
	{#if group.rules.length > 1 || depth > 0}
		<div class="settings-tabs" role="group" aria-label={uiText('Match rules')}>
			{#each matchModes as mode (mode)}
				<button aria-pressed={group.match === mode} onclick={() => (group.match = mode)}>
					{uiText(mode === 'all' ? 'Match all of these' : 'Match any of these')}
				</button>
			{/each}
		</div>
	{/if}
	{#each group.rules as node, i (node)}
		{#if i > 0}<small class="join"
				>{uiText(group.match === 'all' ? 'AND' : 'OR')}</small
			>{/if}
		{#if 'rules' in node}
			<div class="nested" role="group" aria-label={uiText('Rule group')}>
				<div class="group-heading">
					<strong>{uiText('Rule group')}</strong>
					<button
						class="icon-button"
						aria-label={uiText('Remove group')}
						onclick={() => group.rules.splice(i, 1)}><X size={16} /></button
					>
				</div>
				{@render ruleGroup(node, depth + 1)}
			</div>
		{:else}
			{@const rule = node}
			{#if editing === rule}
				<div class="rule-fields">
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
				</div>
			{/if}
			<div class="rule-row">
				{#if editing !== rule}<button class="edit-rule" onclick={() => (editing = rule)}>
						<span>{rule.value.trim() ? browseRuleLabel(rule) : uiText('Edit rule')}</span><Pencil
							size={16}
						/>
					</button>{:else}
					<button
						class="text-button remove"
						aria-label={uiText('Remove rule')}
						onclick={() => group.rules.splice(i, 1)}
					>
						<X size={16} />{uiText('Remove rule')}
					</button>{/if}
			</div>
		{/if}
	{/each}
	<div class="actions">
		<button class="secondary" onclick={() => addRule(group)}
			><Plus size={17} />{uiText('Add rule')}</button
		>
		{#if depth < 7}<button class="text-button" onclick={() => addGroup(group)}
				><FolderPlus size={17} />{uiText('Add group')}</button
			>{/if}
	</div>
{/snippet}

<section aria-label={uiText('Smart filters')} role="group">
	<h3>{uiText('Smart filters')}</h3>
	{@render ruleGroup(draft, 0)}
	{#if dirty}<button
			class="primary apply"
			disabled={!valid}
			onclick={() => apply(draft.rules.length ? $state.snapshot(draft) : undefined)}
			>{uiText('Apply')}</button
		>{/if}
</section>

<style>
	section,
	.nested {
		display: grid;
		gap: 0.5rem;
		min-width: 0;
	}
	section {
		padding-block: 0.75rem;
		border-block-start: 1px solid var(--line);
	}
	h3 {
		margin: 0;
		font-size: 1rem;
	}
	.group-heading,
	.actions,
	.rule-row,
	.edit-rule {
		display: flex;
		gap: 0.5rem;
		align-items: center;
	}
	.group-heading,
	.edit-rule {
		justify-content: space-between;
	}
	.group-heading .icon-button {
		flex: none;
	}
	.nested {
		margin-block: 0.15rem;
		border-inline-start: 2px solid var(--accent);
		padding-inline-start: 0.6rem;
	}
	.actions {
		flex-wrap: wrap;
	}
	.actions button,
	.remove {
		display: inline-flex;
		align-items: center;
		gap: 0.35rem;
	}
	.rule-fields {
		display: grid;
		grid-template-columns: repeat(auto-fit, minmax(min(100%, 8rem), 1fr));
		gap: 0.45rem;
	}
	.rule-fields label {
		display: grid;
		gap: 0.2rem;
		min-width: 0;
		font-size: 0.85rem;
		color: var(--muted);
	}
	.rule-fields label:last-child {
		grid-column: 1/-1;
	}
	input {
		width: 100%;
		min-width: 0;
	}
	.edit-rule {
		flex: 1;
		min-height: 44px;
		min-width: 0;
		text-align: start;
		padding: 0.45rem 0;
	}
	.edit-rule span {
		overflow-wrap: anywhere;
	}
	.edit-rule :global(svg) {
		flex: none;
	}
	.remove,
	.join {
		color: var(--muted);
	}
	.apply {
		justify-self: start;
	}
</style>
