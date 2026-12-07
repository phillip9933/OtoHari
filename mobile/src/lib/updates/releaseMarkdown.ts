import MarkdownIt from 'markdown-it';

const markdown = new MarkdownIt({ html: false, linkify: false });
markdown.validateLink = (value) => {
	try {
		const url = new URL(value);
		return url.protocol === 'https:' && !url.username && !url.password;
	} catch {
		return false;
	}
};
markdown.renderer.rules.link_open = (tokens, index, options, _env, renderer) => {
	tokens[index].attrSet('target', '_blank');
	tokens[index].attrSet('rel', 'noopener noreferrer');
	return renderer.renderToken(tokens, index, options);
};
// Release notes never need to contact an image host.
markdown.renderer.rules.image = (tokens, index) => markdown.utils.escapeHtml(tokens[index].content);

export function renderNotes(notes: string) {
	return markdown.render(notes.slice(0, 8000));
}
