(() => {
  const toggle = document.querySelector('.menu-toggle');
  const menu = document.querySelector('#section-menu');
  const header = document.querySelector('.site-header');
  const updateHeaderClearance = () => {
    document.documentElement.style.setProperty('--header-clearance', `${header.getBoundingClientRect().height + 8}px`);
  };
  new ResizeObserver(updateHeaderClearance).observe(header);
  updateHeaderClearance();

  // A fragment on <details> itself does not open the disclosure natively.
  const revealGuide = () => {
    const target = document.getElementById(location.hash.slice(1));
    if (!target?.matches('details.guide-acc')) return;
    target.open = true;
    target.querySelector('summary').focus({ preventScroll: true });
  };
  window.addEventListener('hashchange', revealGuide);
  // WebKit can reset focus during initial fragment navigation. Wait for
  // navigation to finish and avoid stealing focus if the reader has moved on.
  window.addEventListener('pageshow', event => {
    if (event.persisted) return;
    requestAnimationFrame(() => {
      if (document.activeElement === document.body) revealGuide();
    });
  });
  revealGuide();

  const close = () => {
    toggle.setAttribute('aria-expanded', 'false');
    menu.classList.remove('is-open');
  };
  toggle.addEventListener('click', () => {
    const open = toggle.getAttribute('aria-expanded') !== 'true';
    toggle.setAttribute('aria-expanded', String(open));
    menu.classList.toggle('is-open', open);
  });
  menu.addEventListener('click', event => {
    if (event.target.closest('a')) close();
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && toggle.getAttribute('aria-expanded') === 'true') {
      close();
      toggle.focus();
    }
  });
  document.addEventListener('click', event => {
    if (!event.target.closest('.site-header')) close();
  });
  matchMedia('(min-width: 1081px)').addEventListener('change', close);
})();
