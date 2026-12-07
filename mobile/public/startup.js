// This script must run before the module bundle, including on older Android WebViews.
if (!Object.hasOwn) {
	Object.defineProperty(Object, 'hasOwn', {
		configurable: true,
		writable: true,
		value: function (object, key) {
			return Object.prototype.hasOwnProperty.call(object, key);
		}
	});
}

window.setTimeout(function () {
	var help = document.getElementById('startup-help');
	if (!help) return;
	var engine = /Chrome\/([\d.]+)/.exec(navigator.userAgent);
	if (engine) document.getElementById('startup-engine').textContent = 'WebView reports Chromium ' + engine[1];
	help.hidden = false;
}, 6000);
