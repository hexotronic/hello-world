/*
 * VidGrab – Brücke zwischen Firefox (browser.*) und Chromium (chrome.*).
 * Wird überall als erstes Skript geladen.
 */
(function (root) {
  'use strict';

  if (typeof root.browser === 'undefined' && typeof root.chrome !== 'undefined') {
    root.browser = root.chrome; // Chromium (MV3): chrome.* liefert ebenfalls Promises
  }

  let isChromium = false;
  try {
    isChromium = root.browser.runtime.getURL('').startsWith('chrome-extension:');
  } catch (e) { /* außerhalb einer Erweiterung (Tests) */ }

  /**
   * onMessage-Listener, der in beiden Browsern asynchron antworten kann.
   * Chromium unterstützt keine zurückgegebenen Promises, nur sendResponse + `return true`.
   */
  function addMessageListener(handler) {
    root.browser.runtime.onMessage.addListener((msg, sender, sendResponse) => {
      let result;
      try {
        result = handler(msg, sender);
      } catch (e) {
        return false;
      }
      if (result && typeof result.then === 'function') {
        result.then((value) => sendResponse(value), () => sendResponse(undefined));
        return true;
      }
      return false;
    });
  }

  root.VidGrabCompat = { isChromium, addMessageListener };
})(typeof globalThis !== 'undefined' ? globalThis : this);
