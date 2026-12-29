/**
 * AntiGem VFX Studio — page-agent.js
 * Injected into persistent-cookie Google Flow & Google Vids WebViews.
 * Exposes local DOM tool handlers for the Director agent loop:
 *  - flowGenerateVideo(prompt, startFramePath, endFramePath)
 *  - vidsGenerateScene(prompt, assetPaths)
 *  - findLatestMediaUrl()
 *  - stop()
 */
(() => {
  if (window.__ANTIGEM_AGENT__ && window.__ANTIGEM_AGENT__.version === '1.0.0') {
    return;
  }

  let aborted = false;

  function log(level, message) {
    try {
      if (window.AntiGemNative && typeof window.AntiGemNative.onAgentLog === 'function') {
        window.AntiGemNative.onAgentLog(level, String(message));
      }
    } catch (_) {}
  }

  function findPromptInput() {
    const selectors = [
      'textarea[placeholder*="prompt" i]',
      'textarea[placeholder*="describe" i]',
      'textarea[placeholder*="scene" i]',
      'textarea[aria-label*="prompt" i]',
      'div[contenteditable="true"][role="textbox"]',
      'textarea',
    ];
    for (const sel of selectors) {
      const candidates = Array.from(document.querySelectorAll(sel));
      const visible = candidates.find((node) => {
        const rect = node.getBoundingClientRect();
        return rect.width > 80 && rect.height > 24 && !node.disabled;
      });
      if (visible) return visible;
    }
    return null;
  }

  function setInputValue(node, text) {
    node.focus();
    if (node.tagName === 'TEXTAREA' || node.tagName === 'INPUT') {
      const proto = Object.getOwnPropertyDescriptor(
        node.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype,
        'value'
      );
      if (proto && proto.set) {
        proto.set.call(node, text);
      } else {
        node.value = text;
      }
      node.dispatchEvent(new Event('input', { bubbles: true }));
      node.dispatchEvent(new Event('change', { bubbles: true }));
      return true;
    }
    if (node.isContentEditable) {
      node.textContent = text;
      node.dispatchEvent(new InputEvent('input', { bubbles: true, data: text }));
      return true;
    }
    return false;
  }

  function findGenerateButton() {
    const labels = ['generate', 'create', 'make video', 'submit', 'run'];
    const buttons = Array.from(document.querySelectorAll('button, [role="button"]'));
    return buttons.find((btn) => {
      if (btn.disabled) return false;
      const rect = btn.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) return false;
      const txt = `${btn.innerText || ''} ${btn.getAttribute('aria-label') || ''}`.toLowerCase();
      return labels.some((label) => txt.includes(label));
    }) || null;
  }

  function findLatestMediaUrl() {
    const videos = Array.from(document.querySelectorAll('video'));
    for (let i = videos.length - 1; i >= 0; i -= 1) {
      const v = videos[i];
      const src = v.currentSrc || v.src || (v.querySelector('source') && v.querySelector('source').src) || '';
      if (src && /^https?:\/\//i.test(src)) {
        if (window.AntiGemNative && window.AntiGemNative.onMediaDetected) {
          window.AntiGemNative.onMediaDetected(src);
        }
        return JSON.stringify({ ok: true, url: src });
      }
    }
    const links = Array.from(document.querySelectorAll('a[download], a[href*=".mp4"]'));
    for (let i = links.length - 1; i >= 0; i -= 1) {
      const href = links[i].href || '';
      if (href && /^https?:\/\//i.test(href)) {
        return JSON.stringify({ ok: true, url: href });
      }
    }
    return JSON.stringify({ ok: false, url: '', error: 'No generated <video> URL detected yet' });
  }

  function flowGenerateVideo(prompt, startFramePath, endFramePath) {
    aborted = false;
    log('info', `Flow prompt requested (${(prompt || '').slice(0, 60)}...)`);
    if (aborted) return JSON.stringify({ ok: false, error: 'Aborted' });

    const input = findPromptInput();
    if (!input) {
      log('warn', 'Flow prompt box not found. Ensure you are logged in on Google Flow.');
      return JSON.stringify({
        ok: false,
        error: 'Prompt textarea not found on current page. Open Flow and sign in manually.',
        url: window.location.href,
      });
    }

    setInputValue(input, prompt || '');
    const btn = findGenerateButton();
    if (!btn) {
      log('warn', 'Prompt populated, waiting for user to click Generate.');
      return JSON.stringify({
        ok: true,
        status: 'prompt_filled',
        note: 'Prompt filled; click Generate manually or retry once button activates.',
        start_frame_path: startFramePath || null,
        end_frame_path: endFramePath || null,
      });
    }

    btn.click();
    log('info', 'Clicked Flow Generate button. Use download_to_project once video renders.');
    return JSON.stringify({
      ok: true,
      status: 'generation_started',
      start_frame_path: startFramePath || null,
      end_frame_path: endFramePath || null,
    });
  }

  function vidsGenerateScene(prompt, assetPaths) {
    aborted = false;
    const assets = Array.isArray(assetPaths) ? assetPaths : [];
    log('info', `Vids scene requested with ${assets.length} asset(s).`);
    const input = findPromptInput();
    if (!input) {
      return JSON.stringify({
        ok: false,
        error: 'Scene prompt input not found on Google Vids. Sign in and open a Vids draft.',
        url: window.location.href,
      });
    }
    setInputValue(input, prompt || '');
    const btn = findGenerateButton();
    if (btn) {
      btn.click();
      return JSON.stringify({
        ok: true,
        status: 'vids_generation_started',
        asset_paths: assets,
      });
    }
    return JSON.stringify({
      ok: true,
      status: 'vids_prompt_filled',
      asset_paths: assets,
    });
  }

  function pollForMedia(timeoutMs = 90000) {
    aborted = false;
    const deadline = Date.now() + Number(timeoutMs || 90000);
    const timer = setInterval(() => {
      if (aborted || Date.now() > deadline) {
        clearInterval(timer);
        if (window.AntiGemNative && window.AntiGemNative.onAsyncResult) {
          window.AntiGemNative.onAsyncResult(
            JSON.stringify({ ok: false, error: aborted ? 'Stopped' : 'Media poll timed out' })
          );
        }
        return;
      }
      const probe = JSON.parse(findLatestMediaUrl());
      if (probe.ok && probe.url) {
        clearInterval(timer);
        log('info', `Auto-detected rendered media: ${probe.url}`);
        if (window.AntiGemNative && window.AntiGemNative.onAsyncResult) {
          window.AntiGemNative.onAsyncResult(JSON.stringify(probe));
        }
      }
    }, 2500);
    return JSON.stringify({ ok: true, status: 'polling_started', timeout_ms: timeoutMs });
  }

  function stop() {
    aborted = true;
    log('error', 'page-agent.js halted by Emergency Stop.');
  }

  // Passive observer notifies native layer whenever a new video element appears.
  const observer = new MutationObserver(() => {
    if (aborted) return;
    const videos = document.querySelectorAll('video[src^="http"]');
    if (videos.length > 0) {
      const latest = videos[videos.length - 1].src;
      if (latest && window.AntiGemNative && window.AntiGemNative.onMediaDetected) {
        window.AntiGemNative.onMediaDetected(latest);
      }
    }
  });
  if (document.body) {
    observer.observe(document.body, { childList: true, subtree: true });
  }

  window.__ANTIGEM_AGENT__ = {
    version: '1.1.0',
    flowGenerateVideo,
    vidsGenerateScene,
    findLatestMediaUrl,
    pollForMedia,
    stop,
  };

  log('info', 'AntiGem page-agent.js v1.1.0 ready');
})();
