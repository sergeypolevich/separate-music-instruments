// The page's texts: English in the code, the chosen language from the dictionary the server puts before app.js
// (version 21). t() fills {name} placeholders; tn() picks the plural form by the language's rules; N_() only marks a
// text for the catalog (python -m audio_stems.i18n) where it is stored, and t() translates it where it is shown.
const N_ = (text) => text;
const fillIn = (template, values) => template.replace(/\{(\w+)\}/g, (match, name) => (name in values ? String(values[name]) : match));
function t(text, values = {}) {
  const translated = (window.AUDIO_STEMS_I18N || {})[text];
  return fillIn(typeof translated === "string" ? translated : text, values);
}
function tn(count, one, other, values = {}) {
  const forms = (window.AUDIO_STEMS_I18N || {})[other];
  const form = forms && typeof forms === "object"
    ? forms[new Intl.PluralRules(document.documentElement.lang).select(count)] || forms.other
    : count === 1 ? one : other;
  return fillIn(form, { count, ...values });
}

// Texts from the server (errors, the models' names) come in English; the catalog has them too, some with {values}:
// "The file is larger than 500 MB" is found as "The file is larger than {limit} MB".
function tServer(text) {
  const dictionary = window.AUDIO_STEMS_I18N || {};
  if (!text || typeof dictionary[text] === "string") return t(text || "");
  for (const [english, translated] of Object.entries(dictionary)) {
    if (typeof translated !== "string" || !english.includes("{")) continue;
    const names = [];
    const source = english.replace(/[.*+?^$()|[\]\\]/g, "\\$&").replace(/\{(\w+)\}/g, (_match, name) => { names.push(name); return "(.+?)"; });
    const match = new RegExp(`^${source}$`).exec(text);
    if (match) return fillIn(translated, Object.fromEntries(names.map((name, index) => [name, match[index + 1]])));
  }
  return text;
}

// Static texts of index.html are English in the file. translatePage() puts every text and labelled attribute into
// the chosen language and remembers each one's English, so the language changes in place, without a reload. Texts
// app.js built with t() are found by their translation in the previous language; one with values in it (a size, a
// time) changes at its next update.
const englishOf = new WeakMap();  // text node → its English; element → { attribute: its English }
const TRANSLATED_ATTRIBUTES = ["aria-label", "title", "placeholder", "data-short"];  // data-short: the phone's shorter text
function translatePage(previous = {}) {
  const reverse = new Map(Object.entries(previous).filter(([, text]) => typeof text === "string").map(([english, text]) => [text, english]));
  const shownBefore = (english) => (typeof previous[english] === "string" ? previous[english] : english);
  // The remembered English while the text is still what this function put there; else what is shown now.
  const englishFor = (remembered, shown) => (remembered !== undefined && shownBefore(remembered) === shown ? remembered : reverse.get(shown) ?? shown);
  const skipped = (element) => !element || element.closest('[translate="no"], script, style, svg');
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const shown = node.nodeValue.trim();
    if (!/\p{L}/u.test(shown) || skipped(node.parentElement)) continue;
    const english = englishFor(englishOf.get(node), shown);
    englishOf.set(node, english);
    node.nodeValue = node.nodeValue.replace(shown, t(english));
  }
  for (const element of document.body.querySelectorAll(TRANSLATED_ATTRIBUTES.map((name) => `[${name}]`).join())) {
    if (skipped(element)) continue;
    const remembered = englishOf.get(element) || {};
    for (const name of TRANSLATED_ATTRIBUTES) {
      const shown = element.getAttribute(name);
      if (!shown || !/\p{L}/u.test(shown)) continue;
      remembered[name] = englishFor(remembered[name], shown);
      element.setAttribute(name, t(remembered[name]));
    }
    englishOf.set(element, remembered);
  }
}
translatePage();
document.documentElement.classList.remove("i18n-pending");
const formatDecimal = (value) => new Intl.NumberFormat(document.documentElement.lang, { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(value);

const stateDescriptions = {
  queued: N_("Queued"),
  searching: N_("Finding the source"),
  downloading: N_("Downloading audio"),
  downloaded: N_("Audio downloaded"),
  separating: N_("Separating stems"),
  completed: N_("Done"),
  failed: N_("Processing failed"),
  cancelled: N_("Task cancelled"),
};

const batchActiveStates = new Set(["queued", "processing"]);
const form = document.querySelector("#submit-form");
const inputField = document.querySelector("#inputs");
const modelOptions = document.querySelector("#model-options");
let selectedModel = "";
const formMessage = document.querySelector("#form-message");
const submitButton = document.querySelector("#submit-button");
const openFileButton = document.querySelector("#open-file");
const fileInput = document.querySelector("#file-input");
const dropOverlay = document.querySelector("#drop-overlay");
const searchOverlay = document.querySelector("#search-overlay");
const searchTrigger = document.querySelector("#search-trigger");
const projectTabs = document.querySelector("#project-tabs");
// No browser menu on the right button: it moves the zoomed waveforms. Text fields keep it (paste); ?dev_mode in the
// address gives it back everywhere (inspect).
const devMode = new URLSearchParams(location.search).has("dev_mode");
document.addEventListener("contextmenu", (event) => {
  const text = event.target instanceof Element && event.target.closest('textarea, [contenteditable="true"], input:not([type]), input[type="text"], input[type="search"], input[type="url"], input[type="number"]');
  if (!devMode && !text) event.preventDefault();
});
const projectEmpty = document.querySelector("#project-empty");
const projectDetail = document.querySelector("#project-detail");
const detailTitle = document.querySelector("#detail-title");
// At most two lines (CSS); a longer title fades out at the end of the second line instead of scrolling.
const markClippedTitle = () => { detailTitle.toggleAttribute("data-clipped", detailTitle.scrollHeight > detailTitle.clientHeight + 1); };
new ResizeObserver(markClippedTitle).observe(detailTitle);
// The name the user gave, else the source's title, else what was typed.
const projectName = (project) => project.name || project.title || project.input_value;
const detailControls = document.querySelector("#detail-controls");  // the master volume, over the mixer column
const detailTransport = document.querySelector("#detail-transport");  // ▶ ▶4 ⏮, before the title
const detailTime = document.querySelector("#detail-time");
const detailError = document.querySelector("#detail-error");
const playbackPanel = document.querySelector("#playback-panel");
const detailSize = document.querySelector("#detail-size");
let selectedProjectBytes = { disk: 0, shared: 0 };
const deleteProjectButton = document.querySelector("#delete-project");
const saveMixButton = document.querySelector("#save-mix");
// The Android and iPhone apps (app/android, app/ios) show this page too and say so; files there are shared, not
// opened in a folder
const onPhone = ["android", "ios"].includes(window.audioStemsPlatform);
const confirmDialog = document.querySelector("#confirm-dialog");
const confirmError = document.querySelector("#confirm-error");
const confirmButton = document.querySelector("#confirm-action");
const updatesMessage = document.querySelector("#updates-message");
const releaseList = document.querySelector("#release-list");
const checkUpdatesButton = document.querySelector("#check-updates");
const themeButtons = document.querySelectorAll("[data-theme-choice]");
const accentHueField = document.querySelector("#accent-hue");
const themeColorMeta = document.querySelector('meta[name="theme-color"]');
const settingsOverlay = document.querySelector("#settings-overlay");
const helpOverlay = document.querySelector("#help-overlay");
const queueTrigger = document.querySelector("#queue-trigger");
const queuePopover = document.querySelector("#queue-popover");
const tabsTrigger = document.querySelector("#tabs-trigger");
const tabsPopover = document.querySelector("#tabs-popover");
const setsTrigger = document.querySelector("#sets-trigger");
const setsPopover = document.querySelector("#sets-popover");
let pollingTimer = null;
let activeTransport = null;
let activeMixer = null;
// Actions of the open project's player, used by the global hotkeys (null while none is ready).
let activeControls = null;
let activeAudioContext = null;
let playbackSetupId = 0;
let playbackKey = "";
// Position, play state, speed and metronome to restore when a project switches to upgraded stems.
let pendingResume = null;
let selectedProjectId = null;
let selectedProjectTitle = "";
let selectedJobId = null;

// Icons are drawn in the same 24px grid as the static SVG icons in index.html (lucide style, ISC). The vocal, bass and
// guitar icons are the user's own (1024 units), the drum and the hare are drawn after the user's pictures; piano (four keys of
// it) and other are Delapouite's from game-icons.net (CC BY 3.0, see THIRD_PARTY.md). All are scaled to the grid.
const transportIcons = {
  play: '<path d="M8 5.5v13l10.5-6.5z" fill="currentColor" stroke="none"/>',
  pause: '<rect x="6" y="5" width="4" height="14" rx="1" fill="currentColor" stroke="none"/><rect x="14" y="5" width="4" height="14" rx="1" fill="currentColor" stroke="none"/>',
  start: '<path d="M6 5v14"/><path d="M18 5.5v13L8.5 12z" fill="currentColor" stroke="none"/>',
  metronome: '<path d="M9 3h6l4 18H5z"/><path d="M12 16l5-9"/><path d="M7 15h10"/>',
  countin: '<text x="6.5" y="17" font-size="14" font-weight="700" fill="currentColor" stroke="none" text-anchor="middle">4</text><path d="M12.5 6.5v11l8.5-5.5z" fill="currentColor" stroke="none"/>',
  vocals: '<g transform="scale(0.031562) translate(-122.8 -73)" fill="currentColor" stroke="none"><path fill-rule="evenodd" d="M356 220C356 259.218 371.357 294.848 396.386 321.206L609.453 321.375L609.5 321.325C634.596 294.956 650 259.277 650 220C650 138.814 584.186 73 503 73C421.814 73 356 138.814 356 220ZM353.5 226.5V204.5H652.5V226.5H353.5Z"/><g opacity=".8"><path d="M412.0 485.0C421.7 623.3 427.2 742.5 430.4 833.4L575.9 833.4C579.0 740.5 584.6 619.6 594.5 485.0Z"/><path d="M594.5 477.5L412 478L404.5 385.5H405.5V351H601.5V386H602.5L594.5 477.5Z"/><path d="M353.5 226.5V204.5H652.5V226.5H353.5Z"/></g></g>',
  drums: '<g transform="scale(.046875)" fill="currentColor" stroke="none"><path fill-rule="evenodd" d="M16 150A240 60 0 0 1 496 150V380A240 60 0 0 1 16 380ZM40 150a216 44 0 1 0 432 0a216 44 0 1 0 -432 0zM16 180A240 60 0 0 0 496 180V190A240 60 0 0 1 16 190ZM16 340A240 60 0 0 0 496 340V350A240 60 0 0 1 16 350ZM109 238H115V277H109ZM109 349H115V388H109ZM108 277h8a12 12 0 0 1 12 12v48a12 12 0 0 1 -12 12h-8a12 12 0 0 1 -12 -12v-48a12 12 0 0 1 12 -12zM110 283h4a8 8 0 0 1 8 8v44a8 8 0 0 1 -8 8h-4a8 8 0 0 1 -8 -8v-44a8 8 0 0 1 8 -8zM205 248.8H211V287.8H205ZM205 359.8H211V398.8H205ZM204 287.8h8a12 12 0 0 1 12 12v48a12 12 0 0 1 -12 12h-8a12 12 0 0 1 -12 -12v-48a12 12 0 0 1 12 -12zM206 293.8h4a8 8 0 0 1 8 8v44a8 8 0 0 1 -8 8h-4a8 8 0 0 1 -8 -8v-44a8 8 0 0 1 8 -8zM301 248.8H307V287.8H301ZM301 359.8H307V398.8H301ZM300 287.8h8a12 12 0 0 1 12 12v48a12 12 0 0 1 -12 12h-8a12 12 0 0 1 -12 -12v-48a12 12 0 0 1 12 -12zM302 293.8h4a8 8 0 0 1 8 8v44a8 8 0 0 1 -8 8h-4a8 8 0 0 1 -8 -8v-44a8 8 0 0 1 8 -8zM397 238H403V277H397ZM397 349H403V388H397ZM396 277h8a12 12 0 0 1 12 12v48a12 12 0 0 1 -12 12h-8a12 12 0 0 1 -12 -12v-48a12 12 0 0 1 12 -12zM398 283h4a8 8 0 0 1 8 8v44a8 8 0 0 1 -8 8h-4a8 8 0 0 1 -8 -8v-44a8 8 0 0 1 8 -8z"/></g>',
  bass: '<g transform="scale(.0234375)" fill="currentColor" stroke="none"><path fill-rule="evenodd" d="M302.386 827.433C302.386 824.233 388.786 408.231 434.653 157.029C480.52 -94.1726 863.456 92.4952 634.655 307.963C585.588 418.364 706.655 534.631 700.255 767.166C635.188 786.366 590.388 833.3 590.388 907.434C590.921 939.434 590.388 969.301 590.388 969.301H428.787C418.12 874.9 294.386 928.767 302.386 827.433ZM378.1191 809.3a39.4669 39.4669 0 1 0 78.9338 0a39.4669 39.4669 0 1 0 -78.9338 0zM416.5201 617.298a39.4669 39.4669 0 1 0 78.9338 0a39.4669 39.4669 0 1 0 -78.9338 0zM455.9871 425.297a39.4669 39.4669 0 1 0 78.9338 0a39.4669 39.4669 0 1 0 -78.9338 0zM495.45410000000004 232.229a39.4669 39.4669 0 1 0 78.9338 0a39.4669 39.4669 0 1 0 -78.9338 0z"/><path d="M187.185 760.766C160.518 743.166 158.385 694.632 204.252 681.832C221.319 638.099 283.186 639.165 284.786 694.632C284.786 694.632 282.119 720.766 315.719 731.433L314.652 735.166L320.519 736.766L314.652 765.033L307.186 762.899L305.586 766.633C276.786 757.033 266.652 785.833 266.652 785.833C240.519 833.3 180.252 809.833 187.185 760.766Z"/><path d="M225.343 572.547C198.677 554.947 196.543 506.413 242.41 493.613C259.477 449.88 321.344 450.946 322.944 506.413C322.944 506.413 320.277 532.547 353.877 543.214L352.811 546.947L358.678 548.547L352.811 576.814L345.344 574.68L343.744 578.414C314.944 568.814 304.811 597.614 304.811 597.614C278.677 645.081 218.41 621.614 225.343 572.547Z"/><path d="M263.744 377.346C237.077 359.746 234.943 311.212 280.81 298.412C297.877 254.678 359.744 255.745 361.344 311.212C361.344 311.212 358.678 337.346 392.278 348.012L391.211 351.746L397.32 353.297L391.986 381.564L383.744 379.479L382.144 383.212C353.344 373.612 343.211 402.412 343.211 402.412C317.077 449.88 256.81 426.413 263.744 377.346Z"/><path d="M301.077 186.411C274.41 168.811 272.277 120.277 318.144 107.477C335.211 63.7438 397.078 64.8105 398.678 120.278C398.678 120.278 396.011 146.411 429.611 157.078L428.545 160.811L434.411 162.411L428.545 190.678L421.078 188.545L419.478 192.278C390.678 182.678 380.544 211.478 380.544 211.478C354.411 258.945 294.144 235.478 301.077 186.411Z"/><path d="M430.387 985.301h160.001v38.699h-160.001z"/></g>',
  guitar: '<g transform="scale(.0234375)" fill="currentColor" stroke="none"><path fill-rule="evenodd" d="M336.5 816.5C336.5 816.5 343.158 793.782 354.382 755.5C356 749.983 357.713 744.142 359.514 738C399.165 602.781 481.753 321.279 540.5 122C590 -4.49998 825.5 35 783 230.5C765.623 288.5 680.5 307.5 680.5 323.5C659.5 355 733.5 570 749 736C708.5 765.5 629.187 791.5 618 921.5C616.677 936.869 618 961 618 961H408C408 961 408.365 953.172 408 948.5C407.257 939 392 907.643 354 880.5C340 870.5 326.391 861.731 336.5 816.5ZM388.0 770.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0zM422.0 654.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0zM456.0 538.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0zM490.0 423.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0zM524.0 306.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0zM558.0 190.0a19.0 19.0 0 1 0 38.0 0a19.0 19.0 0 1 0 -38.0 0z"/><path d="M407 1023.5V977.5H618.5V1023.5H407Z"/><path d="M332 749C341 751.5 354.382 755.5 354.382 755.5L359.514 738L336.5 732C340 704 325.5 697 313 694.5C294.5 690.8 279 704 274.5 725C269.022 750.566 278.869 765.955 297.5 769.5C316 774 327 760 332 749Z"/><path d="M366.172 632.5C375.172 635 388.554 639 388.554 639L393.686 621.5L370.672 615.5C374.172 587.5 359.672 580.5 347.172 578C328.672 574.3 313.172 587.5 308.672 608.5C303.194 634.066 313.041 649.455 331.672 653C350.172 657.5 361.172 643.5 366.172 632.5Z"/><path d="M399.923 517.5C408.923 520 422.306 524 422.306 524L427.437 506.5L404.423 500.5C407.923 472.5 393.423 465.5 380.923 463C362.423 459.3 346.923 472.5 342.423 493.5C336.945 519.066 346.792 534.455 365.423 538C383.923 542.5 394.923 528.5 399.923 517.5Z"/><path d="M433.551 403C442.551 405.5 455.933 409.5 455.933 409.5L461.064 392L438.051 386C441.551 358 427.051 351 414.551 348.5C396.051 344.8 380.551 358 376.051 379C370.572 404.566 380.419 419.955 399.051 423.5C417.551 428 428.551 414 433.551 403Z"/><path d="M467.192 288.5C476.192 291 489.574 295 489.574 295L494.706 277.5L471.692 271.5C475.192 243.5 460.692 236.5 448.192 234C429.692 230.3 414.192 243.5 409.692 264.5C404.214 290.066 414.061 305.455 432.692 309C451.192 313.5 462.192 299.5 467.192 288.5Z"/><path d="M501.494 172C510.494 174.5 523.876 178.5 523.876 178.5L529.008 161L505.994 155C509.494 127 494.994 120 482.494 117.5C463.994 113.8 448.494 127 443.994 148C438.516 173.566 448.363 188.955 466.994 192.5C485.494 197 496.494 183 501.494 172Z"/></g>',
  piano: '<g transform="scale(.046875)" fill="currentColor" stroke="none"><path d="M104 80v352h64V288h-16V80h-48zm96 0v208h-16v144h64V288h-16V80h-32zm80 0v208h-16v144h64V288h-16V80h-32zm80 0v208h-16v144h64V80h-48z"/></g>',
  other: '<g transform="scale(.046875)" fill="currentColor" stroke="none"><path d="M385.853 21.083c-2.876-.097-4.956.287-6.693 1.058 4.438 38.628-3.264 69.792-21.635 99.469-19.234 31.07-49.316 60.967-88.852 100.502l-3.586 3.722 21.079 21.079 3.722-3.586c28.35-28.35 51.736-51.808 74.16-69.922a50.053 50.053 0 0 1 7.662-.918 47.688 47.688 0 0 1 2.582-.033c12.806.18 23.989 5.554 32.149 13.714 16.225 16.225 21.424 44.398-3.31 73.522-8.9-7.421-17.504-10.952-25.503-10.69a24.831 24.831 0 0 0-4.064.47c-10.692 2.138-17.328 9.532-22.984 15.189l-23.334 23.334 12.726 12.728 23.336-23.336c5.657-5.657 10.335-9.575 13.785-10.265a9.39 9.39 0 0 1 2.133-.188c2.622.075 6.14 1.307 11.451 5.711l-39.39 39.39 12.728 12.73 45.961-45.962c36.549-36.548 33.505-81.048 9.193-105.36-8.559-8.558-19.627-14.465-31.962-16.952 1.06-.683 2.12-1.356 3.183-2.014 29.677-18.371 60.841-26.073 99.469-21.635.771-1.737 1.155-3.817 1.058-6.693-.16-4.804-1.931-11.321-5.304-18.549-6.746-14.455-19.647-31.608-34.625-46.586-14.978-14.978-32.131-27.88-46.586-34.625-7.228-3.373-13.745-5.143-18.549-5.304zM217.492 202.584l-15.557 15.557 12.729 12.727 15.556-15.555-12.728-12.729zm23.486 24.596-14.143 14.143 111.723 111.722 14.143-14.14L240.978 227.18zm-50.309 2.227-15.556 15.556 12.728 12.727 15.557-15.555-12.729-12.728zm23.438 24.644-14.143 14.143L311.69 379.916l14.14-14.142L214.108 254.05zm-50.203 2.121-15.557 15.557 12.729 12.729L176.63 268.9l-12.726-12.729zm23.334 24.748-14.143 14.143 111.723 111.723 14.142-14.141L187.238 280.92zm-13.75 39.99L51.355 447.683l12.963 12.963 39.988-38.525c.004.092.001.186.006.279.877 17.378 8.833 33.331 20.701 45.2 11.868 11.867 27.822 19.822 45.2 20.698 17.377.877 35.967-5.7 51.673-21.406l48.791-48.79-12.728-12.73-42.414 42.415c-7.028-7.302-6.922-10.348-6-13.532.964-3.332 5.28-8.376 10.937-14.033l26.162-26.162-12.726-12.728-26.164 26.164c-5.657 5.656-12.655 11.926-15.5 21.755-2.715 9.379.623 20.584 10.172 30.83-10.453 7.99-21.092 10.756-31.297 10.24-12.41-.625-24.387-6.459-33.38-15.45-8.99-8.992-14.824-20.968-15.45-33.377-.334-6.622.726-13.428 3.681-20.246l65.117-62.735-17.6-17.601zM33.796 455.578l-12.728 12.728 22.627 22.627 12.728-12.728-22.627-22.627z"/></g>',
  // Filled, the inner lines cut out. shortcut: fixed mask ids, fine while one speed block is on the page; number
  // them if the snail or the hare is shown twice.
  snail: '<mask id="snail-cut" stroke="none"><rect width="24" height="24" fill="#fff"/><path d="M2 12a6 6 0 1 0 12 0 4 4 0 1 0-8 0 2 2 0 0 0 4 0" stroke="#000" stroke-width="1.2"/></mask><mask id="snail-gap" stroke="none"><rect width="24" height="24" fill="#fff"/><circle cx="10" cy="12" r="9.1" fill="#000"/></mask><g fill="currentColor" stroke="none"><circle cx="10" cy="12" r="8" mask="url(#snail-cut)"/><path mask="url(#snail-gap)" d="M2 20.2h12c3.5 0 4.6-3.2 4.6-7.2V7a1.9 1.9 0 0 1 3.8 0v6c0 5-3.8 9-8.4 9H2a.9.9 0 0 1 0-1.8z"/></g><path d="M19.7 5.4 18.8 2.6M21.3 5.4l.9-2.8" stroke-width="1.3"/>',
  rabbit: '<path fill="currentColor" stroke="none" fill-rule="evenodd" d="M17.1 2.9C16.9 2.8 16.9 2.9 16.9 2.9C16.8 2.9 16.7 2.8 16.7 3.1C16.7 3.3 17.1 4.4 16.8 4.6C16.6 4.7 15.5 4.2 15.2 4.1C14.8 4.0 14.8 4.1 14.7 4.1C14.6 4.1 14.6 4.1 14.6 4.2C14.6 4.3 14.5 4.4 14.6 4.6C14.6 4.8 14.8 5.1 14.9 5.4C15.0 5.6 15.2 5.8 15.4 6.0C15.5 6.2 15.7 6.4 16.1 6.6C16.4 6.8 17.1 7.1 17.4 7.2C17.7 7.4 17.9 7.5 18.0 7.6C18.1 7.7 18.1 7.7 18.0 7.8C18.0 7.8 17.9 7.9 17.8 7.9C17.7 8.0 17.4 8.0 17.3 8.0C17.1 8.1 17.2 8.1 16.7 8.0C16.2 7.9 14.9 7.6 14.1 7.4C13.3 7.3 12.6 7.1 12.0 7.0C11.3 7.0 10.7 7.0 10.1 7.0C9.6 7.1 9.3 7.2 9.0 7.3C8.6 7.4 8.3 7.5 8.0 7.6C7.6 7.8 7.3 7.9 6.9 8.2C6.5 8.4 5.8 9.0 5.5 9.1C5.3 9.3 5.5 9.2 5.4 9.1C5.4 9.0 5.3 8.8 5.3 8.7C5.2 8.7 5.1 8.6 5.0 8.6C4.9 8.6 4.7 8.6 4.5 8.7C4.4 8.7 4.2 8.8 4.1 9.0C3.9 9.1 3.8 9.3 3.7 9.5C3.6 9.6 3.6 9.8 3.5 10.0C3.5 10.1 3.4 10.2 3.4 10.4C3.4 10.6 3.3 11.0 3.3 11.2C3.3 11.4 3.3 11.5 3.5 11.8C3.7 12.0 4.2 12.5 4.3 12.7C4.5 12.9 4.4 12.9 4.4 13.0C4.4 13.2 4.4 13.2 4.4 13.4C4.3 13.6 4.3 13.7 4.0 14.1C3.7 14.6 2.8 15.5 2.5 15.8C2.2 16.2 2.4 15.8 2.1 16.5C1.8 17.2 0.8 19.4 0.6 20.1C0.3 20.8 0.5 20.5 0.5 20.6C0.5 20.8 0.6 21.0 0.7 21.0C0.8 21.1 0.9 21.1 1.0 21.1C1.1 21.1 1.1 21.4 1.5 20.8C1.9 20.2 3.0 18.2 3.4 17.6C3.8 17.0 3.4 17.3 3.9 17.1C4.4 16.8 5.5 16.5 6.3 16.0C7.0 15.5 8.0 14.6 8.5 14.2C9.0 13.8 9.0 13.8 9.3 13.7C9.6 13.5 9.8 13.4 10.1 13.3C10.4 13.2 10.6 13.1 10.9 13.0C11.2 13.0 11.5 12.9 11.8 12.9C12.2 12.9 12.7 12.9 13.0 12.9C13.4 12.9 13.1 12.8 13.9 13.0C14.7 13.2 16.6 13.8 17.8 14.3C18.9 14.7 20.4 15.6 21.0 15.9C21.6 16.2 21.3 16.0 21.5 16.0C21.6 15.9 21.8 15.8 21.9 15.8C22.0 15.7 22.0 15.6 22.0 15.4C22.1 15.3 22.0 15.1 22.0 14.9C22.0 14.8 22.0 14.8 21.9 14.7C21.9 14.7 21.9 14.6 21.7 14.5C21.4 14.4 20.9 14.2 20.6 14.1C20.3 13.9 20.2 13.8 19.9 13.6C19.7 13.5 19.5 13.2 19.3 13.0C19.2 12.8 19.2 12.8 19.2 12.6C19.3 12.4 19.5 12.3 19.8 12.0C20.1 11.7 20.8 11.0 21.0 10.8C21.3 10.6 21.1 10.8 21.3 10.7C21.6 10.7 22.2 10.8 22.5 10.8C22.8 10.7 22.8 10.7 22.9 10.6C23.0 10.5 23.1 10.4 23.2 10.3C23.3 10.3 23.3 10.2 23.4 10.1C23.4 9.9 23.5 9.8 23.5 9.6C23.5 9.5 23.5 9.4 23.5 9.2C23.4 9.0 23.4 8.7 23.3 8.4C23.1 8.2 23.0 7.9 22.8 7.6C22.7 7.3 22.4 7.0 22.1 6.8C21.9 6.5 21.8 6.5 21.5 6.3C21.2 6.2 20.8 6.2 20.4 5.9C20.0 5.5 19.5 4.6 19.1 4.2C18.8 3.8 18.6 3.7 18.2 3.5C17.9 3.3 17.3 3.0 17.1 2.9ZM22.88 9.20a0.48 0.48 0 1 0 -0.95 0a0.48 0.48 0 1 0 0.95 0Z"/>',
  sparkles: '<path d="M9.9 15.5a2 2 0 0 0-1.4-1.4l-6.1-1.6a.5.5 0 0 1 0-1l6.1-1.6a2 2 0 0 0 1.4-1.4l1.6-6.1a.5.5 0 0 1 1 0l1.6 6.1a2 2 0 0 0 1.4 1.4l6.1 1.6a.5.5 0 0 1 0 1l-6.1 1.6a2 2 0 0 0-1.4 1.4l-1.6 6.1a.5.5 0 0 1-1 0z"/><path d="M20 3v4"/><path d="M22 5h-4"/>',
  original: '<path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/>',
  check: '<path d="M20 6 9 17l-5-5"/>',
  close: '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>',
  speaker: '<path d="M11 4.7a.7.7 0 0 0-1.2-.5L6.4 7.6A1.4 1.4 0 0 1 5.4 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.4a1.4 1.4 0 0 1 1 .4l3.4 3.4a.7.7 0 0 0 1.2-.5z"/><path d="M16 9a5 5 0 0 1 0 6"/><path d="M19.4 18.4a9 9 0 0 0 0-12.8"/>',
};

function iconSvg(name) {
  return `<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${transportIcons[name]}</svg>`;
}

function setIcon(button, name) {
  button.innerHTML = iconSvg(name);
}

// The page's log: what was pressed, on which screen, what it asked of the server and how that went, its errors and
// the plugins' steps go to analytics.db (warnings and errors also to logs/app.jsonl), a batch a second and the rest
// when the page closes.
const logSession = Math.random().toString(36).slice(2, 10);
const logQueue = [];
let logTimer = 0;
// The topmost open window by its id (settings, store, confirm…), else the project or the list of projects.
function currentScreen() {
  const dialog = [...document.querySelectorAll("dialog[open]")].pop();
  if (dialog) return (dialog.id || dialog.className.split(" ")[0] || "dialog").replace(/-dialog$/, "").toLowerCase().replace(/[^a-z0-9-]/g, "-").slice(0, 40);
  const overlay = [...document.querySelectorAll(".search-overlay:not([hidden])")].pop();
  if (overlay) return overlay.id.replace(/-overlay$/, "");
  return selectedProjectId ? "project" : "projects";
}
function logEvent(event, details = {}, level = "info", plugin = "") {
  if (logQueue.length >= 500) return;  // the server is gone: keep the first ones
  logQueue.push({ event, level, at: new Date().toISOString(), session: logSession, screen: currentScreen(),
    device: matchMedia("(max-width: 600px), (pointer: coarse)").matches ? "phone" : "desktop",
    plugin, project: selectedProjectId || null, details });
  if (!logTimer) logTimer = window.setTimeout(flushLog, 1000);
}
function flushLog(closing = false) {
  window.clearTimeout(logTimer);
  logTimer = 0;
  while (logQueue.length) {
    const body = JSON.stringify({ events: logQueue.splice(0, 100) });
    if (closing && navigator.sendBeacon) navigator.sendBeacon("/api/v1/client-log", new Blob([body], { type: "application/json" }));
    else fetch("/api/v1/client-log", { method: "POST", body, keepalive: true, headers: { "Content-Type": "application/json" } }).catch(() => {});
  }
}
window.addEventListener("pagehide", () => flushLog(true));
window.addEventListener("error", (event) => logEvent("ui_error", {
  message: String(event.message || ""), source: String(event.filename || "").split("/").pop(), line: event.lineno,
  stack: String((event.error && event.error.stack) || "").slice(0, 2000),
}, "error"));
window.addEventListener("unhandledrejection", (event) => logEvent("ui_error", {
  message: String((event.reason && event.reason.message) || event.reason || ""),
  stack: String((event.reason && event.reason.stack) || "").slice(0, 2000),
}, "error"));
// A control by what a reader would call it; typed text is never logged, only which field it was.
function controlName(element) {
  const text = (element.getAttribute("aria-label") || element.title || element.textContent || "").trim().replace(/\s+/g, " ").slice(0, 60);
  const place = element.closest("dialog, [role=dialog], section, header, footer, [id]");
  return {
    control: element.dataset.action || element.id || element.name || text || element.tagName.toLowerCase(),
    text, place: place && place !== element ? place.id || place.className.split(" ")[0] || place.tagName.toLowerCase() : "",
    ...(element.hasAttribute("aria-pressed") ? { pressed: element.getAttribute("aria-pressed") } : {}),
  };
}
document.addEventListener("click", (event) => {
  const element = event.target.closest && event.target.closest("button, a, summary, [role=button], [role=tab], [role=option], [role=menuitem]");
  if (element) logEvent("ui_click", controlName(element));
}, true);
document.addEventListener("keydown", (event) => {  // shortcuts: the key, never what is typed into a field
  const target = event.target;
  if (event.repeat || ["Shift", "Control", "Alt", "Meta"].includes(event.key)) return;
  if (target.closest && target.closest("input, textarea, select, [contenteditable=true]") && !event.ctrlKey && !event.metaKey && event.key !== "Escape") return;
  logEvent("ui_key", { code: event.code, ctrl: event.ctrlKey || event.metaKey, shift: event.shiftKey });
}, true);
document.addEventListener("change", (event) => {
  const element = event.target;
  if (!(element instanceof HTMLInputElement || element instanceof HTMLSelectElement)) return;
  const shown = element.type === "checkbox" || element.type === "radio" ? element.checked
    : element.type === "range" || element instanceof HTMLSelectElement ? element.value : `(${element.value.length} characters)`;
  logEvent("ui_change", { ...controlName(element), value: shown });
}, true);

async function requestJson(url, options = {}) {
  const method = options.method || "GET", path = String(url).split("?")[0], started = performance.now();
  let response;
  try {
    response = await fetch(url, {
      ...options,
      headers: { "Content-Type": "application/json", ...(options.headers || {}) },
    });
  } catch (error) {
    logEvent("api_unreachable", { method, path, error: String((error && error.message) || error) }, "error");
    throw error;
  }
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    logEvent("api_failed", { method, path, status: response.status, code: body.error?.code || null, message: body.error?.message || null,
      ms: Math.round(performance.now() - started) }, "warning");
    throw new Error(tServer(body.error?.message) || t("The request failed"));
  }
  return body;
}

function setFormMessage(text, isError = false) {
  formMessage.textContent = text;
  formMessage.classList.toggle("error", isError);
}

function openSearch() {
  searchOverlay.hidden = false;
  document.body.classList.add("search-open");
  window.setTimeout(() => inputField.focus(), 0);
}

function closeSearch({ restoreFocus = true } = {}) {
  if (searchOverlay.hidden) return;
  searchOverlay.hidden = true;
  document.body.classList.remove("search-open");
  if (restoreFocus) searchTrigger.focus();
}

const diskUsage = document.querySelector("#disk-usage");
const diskMessage = document.querySelector("#disk-message");
const cleanStorageButton = document.querySelector("#clean-storage");
const deleteAllButton = document.querySelector("#delete-all-projects");
let cleanableBytes = 0;
let projectsBytes = 0;

async function loadStorage() {
  try {
    const report = await requestJson("/api/v1/storage");
    cleanableBytes = report.unused_bytes + report.temp_bytes;
    const rows = [[t("Projects"), report.projects_bytes], [t("Files without a project"), report.unused_bytes],
      [t("Temporary files"), report.temp_bytes], [t("Separation models"), report.models_bytes]];
    diskUsage.replaceChildren(...rows.flatMap(([label, bytes]) => {
      const term = document.createElement("dt");
      term.textContent = label;
      const value = document.createElement("dd");
      value.textContent = formatBytes(bytes);
      return [term, value];
    }));
    cleanStorageButton.disabled = report.busy || cleanableBytes === 0;
    projectsBytes = report.projects_bytes;
    deleteAllButton.disabled = report.busy;
    deleteAllButton.textContent = projectsBytes ? t("Delete all projects ({size})", { size: formatBytes(projectsBytes) }) : t("Delete all projects");
    cleanStorageButton.textContent = cleanableBytes ? t("Clean up {size}", { size: formatBytes(cleanableBytes) }) : t("Clean up");
    diskMessage.textContent = report.busy ? t("Wait until the separation ends: cleaning up and deleting are unavailable while it runs.") : "";
  } catch (error) {
    diskMessage.textContent = error.message;
  }
}

async function cleanStorage() {
  const confirmed = await askConfirm({ title: t("Clean up storage?"), text: t("Files without a project and temporary files ({size}) will be deleted. Projects stay as they are.", { size: formatBytes(cleanableBytes) }), action: t("Delete") });
  if (!confirmed) return;
  cleanStorageButton.disabled = true;
  try {
    const result = await requestJson("/api/v1/storage/cleanup", { method: "POST", body: JSON.stringify({ confirmed: true }) });
    await loadStorage();
    diskMessage.textContent = t("Freed {size}.", { size: formatBytes(result.freed_bytes) });
  } catch (error) {
    diskMessage.textContent = error.message;
    cleanStorageButton.disabled = false;
  }
}

// Deletes every project one by one through the same route as the bin, so shared files and locked
// files are handled the same way.
async function deleteAllProjects() {
  let projects;
  try {
    projects = await requestJson("/api/v1/projects");
  } catch (error) {
    diskMessage.textContent = error.message;
    return;
  }
  if (!projects.length) {
    diskMessage.textContent = t("No projects.");
    return;
  }
  const freed = projectsBytes;
  if (!(await askConfirm({ title: t("Delete all projects ({count})?", { count: projects.length }), text: t("With their audio and stems: {size}. This cannot be undone.", { size: formatBytes(freed) }), action: t("Delete all") }))) return;
  deleteAllButton.disabled = cleanStorageButton.disabled = true;
  cleanupPlayback();  // Windows cannot delete a file the browser is still reading
  const failed = [];
  for (const project of projects) {
    try {
      await requestJson(`/api/v1/projects/${encodeURIComponent(project.project_id)}`, { method: "DELETE" });
    } catch (_error) {
      failed.push(projectName(project));
    }
  }
  selectedProjectId = null;
  selectedProjectTitle = "";
  await loadProjects();
  await loadStorage();
  diskMessage.textContent = failed.length ? t("Could not delete: {names}.", { names: failed.join(", ") }) : t("Projects deleted: {count}. Freed {size}.", { count: projects.length, size: formatBytes(freed) });
}

// Settings open over the project (which keeps playing) and close on a click outside, Esc or ×.
function openSettings() {
  settingsOverlay.hidden = false;
  document.body.classList.add("search-open");
  history.replaceState(null, "", "#settings");
  loadStorage();
  loadModels();
}

function closeSettings() {
  if (settingsOverlay.hidden) return;
  settingsOverlay.hidden = true;
  document.body.classList.remove("search-open");
  history.replaceState(null, "", "#project");
}

// What the keydown handler below does, for the help window («?» in the header). Keep the two in step.
const HOTKEYS = [
  [N_("Play / pause"), N_("Space, Enter")],
  [N_("Back / forward 5 seconds"), "←, →"],
  [N_("To the start"), "Home"],
  [N_("To the start and pause"), "Backspace"],
  [N_("Next / previous stem, in a loop"), "Tab, Shift+Tab"],
  [N_("Open tab 1–9"), "1–9"],
  [N_("Tab: previous / next"), "Q, W"],
  [N_("Select Vocal, Drums, Bass, Guitar, Piano, Other"), "V, D, B, G, P, O"],
  [N_("Solo the selected stem"), "S"],
  [N_("Mute the selected stem"), "M"],
  [N_("Selected stem volume +10% / −10%"), "+, −"],
  [N_("Master volume +5% / −5%"), "↑, ↓"],
  [N_("Open a file or find a song"), /Mac|iPhone|iPad/.test(navigator.platform) ? "⌘F" : "Ctrl+F"],
  [N_("New line in the search field"), "Shift+Enter"],
  [N_("Clear loop"), "Esc"],
  [N_("Close the window"), "Esc"],
];

function openHelp() {
  const list = document.querySelector("#hotkey-list");
  if (!list.childElementCount) {
    list.innerHTML = HOTKEYS.map(([action, keys]) => `<div><dt>${t(action)}</dt><dd>${t(keys).split(", ").map((key) => `<kbd>${key}</kbd>`).join(", ")}</dd></div>`).join("");
  }
  helpOverlay.hidden = false;
  document.body.classList.add("search-open");
}

function closeHelp() {
  if (helpOverlay.hidden) return;
  helpOverlay.hidden = true;
  document.body.classList.remove("search-open");
}

// The queue: what the worker does and what waits (GET /api/v1/queue), with a cancel button for each task.
const workingStates = new Set(["searching", "downloading", "separating", "running"]);
let queueTimer = null;

// The share done is the row's background fill, not a number.
function queueText(item) {
  const left = item.eta_seconds !== null && item.eta_seconds !== undefined ? ` · ${t("{time} left", { time: formatMinutes(item.eta_seconds) })}` : "";
  if (item.kind === "upgrade") return `${t("Quality improvement")}${item.status === "queued" ? ` · ${t("queued")}` : ""}${left}`;
  return `${t(stateDescriptions[item.status] || item.status)}${left}`;
}

function renderQueue(items) {
  queueTrigger.hidden = !items.length;
  if (!items.length) closeQueue();
  const current = items.find((item) => workingStates.has(item.status) && item.progress > 0);
  if (current) {
    queueTrigger.dataset.share = "true";
    queueTrigger.style.setProperty("--queue-progress", String(Math.max(2, Math.round(current.progress * 100))));
  } else {
    delete queueTrigger.dataset.share;
    queueTrigger.style.removeProperty("--queue-progress");
  }
  const label = tn(items.length, "Queue: {count} task", "Queue: {count} tasks");
  queueTrigger.setAttribute("aria-label", label);
  queueTrigger.title = label;
  document.querySelector("#queue-list").replaceChildren(...items.map((item) => {
    const row = document.createElement("div");
    row.className = "queue-item";
    row.dataset.kind = item.kind;
    if (workingStates.has(item.status)) row.style.setProperty("--job-progress", `${Math.round((item.progress || 0) * 100)}%`);
    const title = document.createElement("span");
    title.className = "queue-title";
    title.textContent = item.title;
    title.title = item.title;
    const meta = document.createElement("span");
    meta.className = "queue-meta";
    meta.textContent = queueText(item);
    const cancel = document.createElement("button");
    cancel.type = "button";
    cancel.className = "icon-button";
    cancel.dataset.action = "cancel-task";
    cancel.setAttribute("aria-label", t("Cancel: {title}", { title: item.title }));
    cancel.title = t("Cancel");
    cancel.innerHTML = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M18 6 6 18"/><path d="m6 6 12 12"/></svg>';
    cancel.addEventListener("click", () => cancelTask(item));
    row.append(title, meta, cancel);
    return row;
  }));
}

async function refreshQueue() {
  window.clearTimeout(queueTimer);
  let items = [];
  try {
    items = await requestJson("/api/v1/queue");
  } catch (_error) { /* the API is restarting: the next look shows it */ }
  renderQueue(items);
  queueTimer = window.setTimeout(refreshQueue, items.length ? 2000 : 10000);
}

// A task that runs loses its progress when cancelled, so that one asks first.
async function cancelTask(item) {
  const what = item.kind === "upgrade" ? t("the quality improvement of “{title}”", { title: item.title }) : t("“{title}”", { title: item.title });
  if (workingStates.has(item.status) && !(await askConfirm({ title: t("Cancel {what}?", { what }), text: t("What is already done will be lost."), action: t("Cancel task") }))) return;
  try {
    if (item.kind === "upgrade") {
      await requestJson(`/api/v1/projects/${encodeURIComponent(item.project_id)}/upgrade`, { method: "DELETE" });
    } else {
      await requestJson(`/api/v1/jobs/${encodeURIComponent(item.job_id)}/cancel`, { method: "POST" });
    }
  } catch (error) {
    detailError.textContent = error.message;
    detailError.hidden = false;
  }
  await refreshQueue();
  await loadProjects();
}

function openQueue() {
  queuePopover.hidden = false;
  queueTrigger.setAttribute("aria-expanded", "true");
}

function closeQueue() {
  queuePopover.hidden = true;
  queueTrigger.setAttribute("aria-expanded", "false");
}

function activateScreen(name) {
  if (name === "settings") {
    openSettings();
  } else {
    closeSettings();
    loadProjects();
  }
}

function statusBucket(status) {
  if (status === "completed") return "completed";
  if (status === "failed") return "failed";
  return status;
}

let projectPollTimer = null;
const finishedStates = new Set(["completed", "failed", "cancelled"]);

// While a job runs, the tab fills with its progress; poll until every project has finished.
function scheduleProjectPoll(projects) {
  if (projectPollTimer !== null || !projects.some((project) => !finishedStates.has(project.job_status))) return;
  projectPollTimer = window.setTimeout(() => {
    projectPollTimer = null;
    loadProjects();
  }, 1000);
}

function updateProjectTab(button, project) {
  const nameText = projectName(project);
  const state = t(stateDescriptions[project.job_status] || project.job_status);
  button.dataset.status = statusBucket(project.job_status);
  button.style.setProperty("--job-progress", `${Math.round((project.progress || 0) * 100)}%`);
  button.setAttribute("aria-selected", String(project.project_id === selectedProjectId));
  button.setAttribute("aria-label", `${nameText}. ${state}`);
  button.title = `${nameText} — ${state}`;
  button.firstElementChild.textContent = nameText;
}

// The open project's job, as last seen by the poll: drives its progress bar and the switch to the mixer.
let selectedJobState = null;

// Separation time for one minute of music: "~55 s" or "~11 min".
function perMinuteOfSong(secondsPerSecond) {
  const seconds = secondsPerSecond * 60;
  return seconds < 60 ? t("~{n} s", { n: Math.max(5, Math.round(seconds / 5) * 5) }) : t("~{n} min", { n: Math.round(seconds / 60) });
}

function formatMinutes(seconds) {
  return seconds < 60 ? t("less than a minute") : t("~{n} min", { n: Math.round(seconds / 60) });
}

function etaText(state) {
  if (state.eta_seconds === null || state.eta_seconds === undefined) return "";
  return state.job_status === "separating"
    ? ` · ${t("{time} left", { time: formatMinutes(state.eta_seconds) })}`
    : ` · ${t("separation will take {time}", { time: formatMinutes(state.eta_seconds) })}`;
}

function renderJobProgress(state) {
  let bar = playbackPanel.querySelector(".job-progress");
  if (!bar) {
    const label = document.createElement("p");
    label.className = "job-progress-label";
    bar = document.createElement("div");
    bar.className = "job-progress";
    bar.setAttribute("role", "progressbar");
    bar.setAttribute("aria-valuemin", "0");
    bar.setAttribute("aria-valuemax", "100");
    bar.append(document.createElement("span"));
    const cancel = document.createElement("button");
    cancel.type = "button";
    cancel.className = "icon-button job-cancel";
    cancel.dataset.action = "cancel-job";
    cancel.setAttribute("aria-label", t("Cancel"));
    cancel.title = t("Cancel");
    setIcon(cancel, "close");
    cancel.addEventListener("click", () => cancelTask({
      kind: "job", job_id: selectedJobId, title: selectedProjectTitle, status: selectedJobState?.job_status || "searching" }));
    // The stage over the bar, ✕ right of it; under the tracks (the original audio plays meanwhile), alone before them.
    const status = document.createElement("div");
    status.className = "job-status";
    status.append(label, bar, cancel);
    playbackPanel.querySelector(".separate-again")?.remove();  // «Separate» was pressed: progress again
    const mixer = playbackPanel.querySelector(".mixer-grid");
    if (activeControls && mixer) mixer.after(status);
    else playbackPanel.replaceChildren(status);
    playbackPanel.hidden = false;
  }
  const percent = Math.round((state.progress || 0) * 100);
  bar.firstElementChild.style.width = `${percent}%`;
  bar.setAttribute("aria-valuenow", String(percent));
  playbackPanel.querySelector(".job-progress-label").textContent =
    `${t(stateDescriptions[state.job_status] || state.job_status)} · ${percent}%${etaText(state)}`;
}

function followSelectedJob(projects) {
  const selected = projects.find((project) => project.project_id === selectedProjectId);
  if (!selected) return;
  const wasRunning = selectedJobState && !finishedStates.has(selectedJobState.job_status);
  const sourceReady = (state) => state === "downloaded" || state === "separating";  // polling may miss «downloaded»
  const downloadedNow = sourceReady(selected.job_status) && !sourceReady(selectedJobState?.job_status);
  selectedJobState = selected;
  if (downloadedNow) {
    openProject(selected.project_id);  // the source audio is there: play it while the stems are made
  } else if (!finishedStates.has(selected.job_status)) {
    renderJobProgress(selected);
  } else if (wasRunning) {
    openProject(selected.project_id);  // finished while open: show the mixer (or the error)
  }
}

function renderProjects(projects) {
  libraryProjects = projects;
  scheduleProjectPoll(projects);
  followSelectedJob(projects);
  if (reordering) return;  // the next poll (or the drop's reload) draws them
  renderTabList(projects);
  const shown = shownProjects(projects);
  const tabs = [...projectTabs.querySelectorAll(".project-tab")];
  // Same projects in the same order: update in place, so polling never resets hover, drag or scroll.
  if (tabs.length && tabs.length === shown.length && tabs.every((tab, index) => tab.dataset.projectId === shown[index].project_id)) {
    tabs.forEach((tab, index) => updateProjectTab(tab, shown[index]));
    return;
  }
  if (projects.length === 0) {
    const empty = document.createElement("p");
    empty.className = "tabs-empty";
    empty.textContent = t("Projects will appear here");
    projectTabs.replaceChildren(empty);
    selectedProjectId = null;
    selectedProjectTitle = "";
    projectEmpty.hidden = false;
    projectDetail.hidden = true;
    return;
  }
  if (!shown.length) {
    const empty = document.createElement("p");
    empty.className = "tabs-empty";
    empty.textContent = t("No songs in this set yet: mark them in the list of all songs");
    projectTabs.replaceChildren(empty);
    return;
  }
  projectTabs.replaceChildren(...shown.map((project) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "project-tab";
    button.dataset.projectId = project.project_id;
    button.dataset.jobId = project.job_id;
    button.setAttribute("role", "tab");
    const name = document.createElement("span");
    name.className = "project-tab-name";
    button.append(name);
    updateProjectTab(button, project);
    button.addEventListener("click", () => {
      // On a phone (no title to edit) a second tap on the same tab within 400 ms renames it.
      const now = performance.now();
      const twice = lastTabTap.id === project.project_id && now - lastTabTap.time < 400 && phoneLayout.matches;
      lastTabTap = { id: project.project_id, time: twice ? 0 : now };
      if (twice) renameInTab(button);
      else openProject(project.project_id);
    });
    return button;
  }));
  updateTabFades();
}

let lastTabTap = { id: null, time: 0 };
const phoneLayout = matchMedia("(max-width: 600px)");  // as in app.css, where the title is hidden

// Renaming: in the title on a computer, in a field over the tab after a double tap. Leaving the text saves it,
// Enter too, Esc keeps the old name; an empty name shows the source's title again.
async function renameProject(projectId, text) {
  try {
    await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}`, {
      method: "PATCH", body: JSON.stringify({ name: text.replace(/\s+/g, " ").trim().slice(0, 200) }),
    });
  } catch (error) {
    detailError.textContent = error.message;
    detailError.hidden = false;
  }
  if (projectId === selectedProjectId) await openProject(projectId);  // the title, the tabs and the list
  else await loadProjects();
}

function editName(field, read, cancel, save) {
  const before = read();
  let cancelled = false;
  const onKey = (event) => {
    if (event.key === "Enter") event.preventDefault();
    if (event.key === "Escape") cancelled = true;
    if (event.key === "Enter" || event.key === "Escape") field.blur();
  };
  field.addEventListener("keydown", onKey);
  field.addEventListener("blur", () => {
    field.removeEventListener("keydown", onKey);
    if (cancelled) cancel(before);
    else if (read() !== before) save(read());
  }, { once: true });
}

detailTitle.addEventListener("focus", () => {
  const projectId = selectedProjectId;
  editName(detailTitle, () => detailTitle.textContent, (before) => { detailTitle.textContent = before; },
    (text) => renameProject(projectId, text));
});

function renameInTab(button) {
  const box = button.getBoundingClientRect();
  const field = document.createElement("input");
  field.className = "tab-rename";
  field.value = button.firstElementChild.textContent;
  field.maxLength = 200;
  field.setAttribute("aria-label", t("Project name"));
  Object.assign(field.style, { left: `${box.left}px`, top: `${box.top}px`, width: `${box.width}px`, height: `${box.height}px` });
  document.body.append(field);
  editName(field, () => field.value, () => {}, (text) => renameProject(button.dataset.projectId, text));
  field.addEventListener("blur", () => field.remove(), { once: true });
  field.focus();
  field.select();
}

// The list of every project (the button right of the tabs): a click opens one, ✕ deletes it after a question;
// one still being worked on is cancelled first.
function renderTabList(projects) {
  tabsTrigger.hidden = !projects.length;
  if (!projects.length) closeTabList();
  document.querySelector("#tabs-list").replaceChildren(...projects.map((project) => {
    const nameText = projectName(project);
    const row = document.createElement("div");
    row.className = "queue-item tabs-item";
    row.dataset.projectId = project.project_id;
    row.setAttribute("aria-current", String(project.project_id === selectedProjectId));
    if (!finishedStates.has(project.job_status)) row.style.setProperty("--job-progress", `${Math.round((project.progress || 0) * 100)}%`);
    const title = document.createElement("span");
    title.className = "queue-title";
    title.textContent = nameText;
    title.title = nameText;
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "icon-button";
    remove.dataset.action = "delete-project";
    remove.setAttribute("aria-label", t("Delete: {name}", { name: nameText }));
    remove.title = t("Delete");
    remove.innerHTML = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M18 6 6 18"/><path d="m6 6 12 12"/></svg>';
    remove.addEventListener("click", (event) => {
      event.stopPropagation();
      askToDelete(project, nameText);
    });
    row.addEventListener("click", () => {
      closeTabList();
      openProject(project.project_id);
    });
    row.append(title, remove);
    const set = chosenSet();
    if (set) row.prepend(setMark(set, project, nameText));
    return row;
  }));
}

async function askToDelete(project, nameText) {
  if (!finishedStates.has(project.job_status)) {
    askConfirm({
      title: t("Cancel and delete the project?"),
      text: t("“{name}” is still processing: the processing will stop, the project and its files will be deleted.", { name: nameText }),
      action: t("Cancel and delete"),
      run: () => cancelAndDelete(project),
    });
    return;
  }
  try {
    // The list has no sizes; the project's own record has them, as for the bin.
    const detail = await requestJson(`/api/v1/projects/${encodeURIComponent(project.project_id)}`);
    askDeleteProject(project.project_id, nameText, { disk: detail.disk_bytes || 0, shared: detail.shared_bytes || 0 });
  } catch (error) {
    detailError.textContent = error.message;
    detailError.hidden = false;
  }
}

// The one deletion question, for the bin and for the project list.
function askDeleteProject(projectId, nameText, bytes) {
  const shared = bytes.shared
    ? ` ${t("{size} of shared files stay: another project uses them.", { size: formatBytes(bytes.shared) })}` : "";
  askConfirm({
    title: t("Delete the project?"),
    text: t("The project “{name}”, its source audio and all stems will be deleted. This frees {size}.", { name: nameText, size: formatBytes(bytes.disk) }) + shared,
    action: t("Delete"),
    run: () => deleteProject(projectId),
  });
}

// A running job cannot be deleted: cancel it, wait until the worker has stopped it (cancelled while downloading,
// the worker deletes the project itself), then delete what is left.
async function cancelAndDelete(project) {
  const answer = await requestJson(`/api/v1/jobs/${encodeURIComponent(project.job_id)}/cancel`, { method: "POST" });
  for (let attempt = 0; answer.state !== "deleted" && attempt < 120; attempt += 1) {
    const now = (await requestJson("/api/v1/projects")).find((item) => item.project_id === project.project_id);
    if (!now) break;  // the worker deleted it
    if (finishedStates.has(now.job_status)) return deleteProject(project.project_id);
    await new Promise((resolve) => { window.setTimeout(resolve, 500); });
  }
  if (answer.state !== "deleted" && (await requestJson("/api/v1/projects")).some((item) => item.project_id === project.project_id)) {
    throw new Error(t("The processing is still stopping. Try deleting the project a little later."));
  }
  if (project.project_id === selectedProjectId) {
    cleanupPlayback();
    selectedProjectId = null;
    selectedProjectTitle = "";
  }
  await loadProjects();
}

function openTabList() {
  tabsPopover.hidden = false;
  tabsPopover.style.maxHeight = `${innerHeight - tabsPopover.getBoundingClientRect().top - 12}px`;  // down to the window's bottom
  tabsTrigger.setAttribute("aria-expanded", "true");
}

function closeTabList() {
  tabsPopover.hidden = true;
  tabsTrigger.setAttribute("aria-expanded", "false");
}

// Fades mark the edges where more tabs are hidden.
function updateTabFades() {
  const hidden = projectTabs.scrollWidth - projectTabs.clientWidth;
  projectTabs.classList.toggle("fade-left", projectTabs.scrollLeft > 1);
  projectTabs.classList.toggle("fade-right", projectTabs.scrollLeft < hidden - 1);
}

projectTabs.addEventListener("scroll", updateTabFades, { passive: true });
window.addEventListener("resize", updateTabFades);
// The mouse wheel scrolls the tab strip sideways.
projectTabs.addEventListener("wheel", (event) => {
  if (projectTabs.scrollWidth <= projectTabs.clientWidth) return;
  event.preventDefault();
  projectTabs.scrollLeft += Math.abs(event.deltaY) > Math.abs(event.deltaX) ? event.deltaY : event.deltaX;
}, { passive: false });
// Dragging scrolls the strip; past a 5px threshold the drag no longer counts as a tab click.
let tabDrag = null;
let suppressTabClick = false;
projectTabs.addEventListener("pointerdown", (event) => {
  if (event.button !== 0 || event.pointerType === "touch") return; // touch already scrolls natively
  tabDrag = { id: event.pointerId, x: event.clientX, left: projectTabs.scrollLeft, moved: false };
});
projectTabs.addEventListener("pointermove", (event) => {
  if (!tabDrag || event.pointerId !== tabDrag.id) return;
  if (reordering) {  // the tab was held and lifted: it moves, the strip does not
    tabDrag = null;
    return;
  }
  const dx = event.clientX - tabDrag.x;
  if (!tabDrag.moved && Math.abs(dx) > 5) {
    tabDrag.moved = true;
    projectTabs.setPointerCapture(event.pointerId);
    projectTabs.classList.add("dragging");
  }
  if (tabDrag.moved) projectTabs.scrollLeft = tabDrag.left - dx;
});
function endTabDrag() {
  if (!tabDrag) return;
  if (tabDrag.moved) {
    suppressTabClick = true;
    window.setTimeout(() => { suppressTabClick = false; }, 0);
  }
  projectTabs.classList.remove("dragging");
  tabDrag = null;
}
projectTabs.addEventListener("pointerup", endTabDrag);
projectTabs.addEventListener("pointercancel", endTabDrag);
projectTabs.addEventListener("click", (event) => {
  if (!suppressTabClick) return;
  event.preventDefault();
  event.stopPropagation();
}, true);

// Drag to reorder: the tabs sideways, the project list up and down. The item follows the pointer, the others make
// room, and on release the new order is saved. hold(event): the pointer must first rest 300 ms without moving
// (where a move scrolls: the tab strip, and the list by touch); otherwise a 5 px move starts the drag.
let reordering = false;  // while an item is lifted the polls leave the tabs and the list alone

function reorderable(container, scroller, selector, axis, hold, save) {
  const along = (event) => (axis === "x" ? event.clientX : event.clientY);
  const scrolled = () => (axis === "x" ? scroller.scrollLeft : scroller.scrollTop);
  const translate = (offset) => (axis === "x" ? `translateX(${offset}px)` : `translateY(${offset}px)`);
  let drag = null;
  let suppressClick = false;
  const place = () => {
    const [low, high] = drag.edges[drag.from];
    const [first, last] = [drag.edges[0][0], drag.edges[drag.edges.length - 1][1]];
    const offset = Math.min(Math.max(drag.at + scrolled() - drag.start, first - low), last - high);  // within the row
    const centre = (low + high) / 2 + offset;
    drag.to = drag.from;
    drag.edges.forEach(([a, b], index) => {
      if (index > drag.from && centre >= (a + b) / 2) drag.to = index;  // >=: the row's ends are reachable
      if (index < drag.from && centre <= (a + b) / 2 && drag.to === drag.from) drag.to = index;
    });
    drag.items.forEach((item, index) => {
      const room = index > drag.from && index <= drag.to ? -drag.size : index < drag.from && index >= drag.to ? drag.size : 0;
      item.style.transform = item === drag.item ? `${translate(offset)} scale(1.04)` : room ? translate(room) : "";
    });
  };
  const autoScroll = () => {  // near an edge the list scrolls on by itself, so an item can go past what is visible
    if (!drag?.lifted) return;
    const box = scroller.getBoundingClientRect();
    const [low, high] = axis === "x" ? [box.left, box.right] : [box.top, box.bottom];
    const step = drag.at < low + 32 ? -8 : drag.at > high - 32 ? 8 : 0;
    if (step) {
      if (axis === "x") scroller.scrollLeft += step;
      else scroller.scrollTop += step;
      place();
    }
    requestAnimationFrame(autoScroll);
  };
  const lift = () => {
    window.clearTimeout(drag.timer);
    drag.items = [...container.querySelectorAll(selector)];
    drag.edges = drag.items.map((item) => {  // in the content's coordinates, so scrolling moves the item along
      const box = item.getBoundingClientRect();
      return axis === "x" ? [box.left + scrolled(), box.right + scrolled()] : [box.top + scrolled(), box.bottom + scrolled()];
    });
    drag.from = drag.items.indexOf(drag.item);
    const [low, high] = drag.edges[drag.from];
    const next = drag.edges[drag.from + 1];
    const previous = drag.edges[drag.from - 1];
    drag.size = high - low + (next ? next[0] - high : previous ? low - previous[1] : 0);  // its length and the gap
    drag.lifted = reordering = true;
    container.setPointerCapture(drag.pointer);
    container.classList.add("reordering");
    drag.item.classList.add("lifted");
    place();
    autoScroll();
  };
  const end = (event) => {
    if (!drag || event.pointerId !== drag.pointer) return;
    window.clearTimeout(drag.timer);
    const { lifted, items, from, to, item, x, y } = drag;
    drag = null;
    if (!lifted) return;
    reordering = false;
    container.classList.remove("reordering");  // first: the items jump into place instead of sliding back
    item.classList.remove("lifted");
    items.forEach((other) => { other.style.transform = ""; });
    if (Math.hypot(event.clientX - x, event.clientY - y) > 5) {  // a slow click still opens the tab
      suppressClick = true;  // the release after a drag is not a click on the item
      window.setTimeout(() => { suppressClick = false; }, 0);
    }
    if (event.type === "pointercancel" || to === from) return;
    container.insertBefore(item, to > from ? items[to].nextSibling : items[to]);
    save([...container.querySelectorAll(selector)].map((other) => other.dataset.projectId));
  };
  container.addEventListener("pointerdown", (event) => {
    const item = event.target.closest(selector);
    if (!item || event.button !== 0 || event.target.closest("[data-action]")) return;
    drag = { item, pointer: event.pointerId, x: event.clientX, y: event.clientY, at: along(event), start: along(event) + scrolled(), lifted: false, timer: null };
    if (hold(event)) drag.timer = window.setTimeout(lift, 300);
  });
  container.addEventListener("pointermove", (event) => {
    if (!drag || event.pointerId !== drag.pointer) return;
    drag.at = along(event);
    if (drag.lifted) place();
    else if (Math.hypot(event.clientX - drag.x, event.clientY - drag.y) > 5) {
      if (drag.timer) {  // moved before the hold ended: a scroll, not a drag
        window.clearTimeout(drag.timer);
        drag = null;
      } else lift();
    }
  });
  container.addEventListener("pointerup", end);
  container.addEventListener("pointercancel", end);
  container.addEventListener("touchmove", (event) => { if (drag?.lifted) event.preventDefault(); }, { passive: false });
  container.addEventListener("contextmenu", (event) => { if (drag) event.preventDefault(); });  // a long press
  container.addEventListener("click", (event) => {
    if (!suppressClick) return;
    event.preventDefault();
    event.stopPropagation();
  }, true);
}

async function saveProjectOrder(projectIds) {
  try {
    await requestJson("/api/v1/projects/order", { method: "PUT", body: JSON.stringify({ project_ids: projectIds }) });
  } catch (error) {  // the list changed meanwhile (409): the reload shows the server's order
    detailError.textContent = error.message;
    detailError.hidden = false;
  }
  loadProjects();
}

// In a set the tabs are its songs, so dragging them orders the set; the list of all songs orders the library.
reorderable(projectTabs, projectTabs, ".project-tab", "x", () => true,
  (ids) => (chosenSet() ? saveSetSongs(chosenSet(), ids) : saveProjectOrder(ids)));
reorderable(document.querySelector("#tabs-list"), tabsPopover, ".tabs-item", "y", (event) => event.pointerType !== "mouse", saveProjectOrder);

// Sets of songs (version 31), e.g. a rehearsal or a band. With none the tabs are the whole library, as before; a
// chosen set (remembered on this device) shows its songs in its order, and a song added meanwhile joins it.
let songSets = [];
let chosenSetId = null;
try { chosenSetId = localStorage.getItem("audio-stems-set") || null; } catch (_error) { /* storage blocked */ }
let libraryProjects = [];

function chosenSet() {
  return songSets.find((set) => set.set_id === chosenSetId) || null;
}

function shownProjects(projects) {
  const set = chosenSet();
  if (!set) return projects;
  const byId = new Map(projects.map((project) => [project.project_id, project]));
  return set.project_ids.map((id) => byId.get(id)).filter(Boolean);
}

async function loadSets() {
  try {
    songSets = await requestJson("/api/v1/sets");
  } catch (_error) {
    songSets = [];  // the tabs show the library
  }
  renderSets();
}

function setMark(set, project, nameText) {
  const inSet = set.project_ids.includes(project.project_id);
  const mark = document.createElement("button");
  mark.type = "button";
  mark.className = "set-mark";
  mark.dataset.action = "toggle-set";
  mark.setAttribute("aria-pressed", String(inSet));
  mark.setAttribute("aria-label", t("In the set “{set}”: {name}", { set: set.name, name: nameText }));
  mark.title = inSet ? t("Remove from the set") : t("Add to the set");
  setIcon(mark, "check");
  mark.addEventListener("click", (event) => {
    event.stopPropagation();
    saveSetSongs(set, inSet ? set.project_ids.filter((id) => id !== project.project_id) : [...set.project_ids, project.project_id]);
  });
  return mark;
}

function renderSets() {
  const set = chosenSet();
  const name = document.querySelector("#sets-name");
  name.textContent = set ? set.name : t("All songs");
  name.hidden = !songSets.length;
  setsTrigger.toggleAttribute("data-chosen", Boolean(set));
  setsTrigger.title = set ? t("Set: {name}", { name: set.name }) : t("Song sets");
  setsTrigger.setAttribute("aria-label", setsTrigger.title);
  const row = (id, text) => {
    const item = document.createElement("div");
    item.className = "queue-item sets-item";
    item.dataset.setId = id || "";
    item.setAttribute("aria-current", String(id === (set?.set_id || null)));
    const title = document.createElement("span");
    title.className = "queue-title";
    title.textContent = title.title = text;
    item.append(title);
    item.addEventListener("click", () => chooseSet(id));
    return item;
  };
  const actions = document.createElement("div");
  actions.className = "sets-actions";
  const action = (text, run) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "sets-action";
    button.textContent = text;
    button.addEventListener("click", () => run(button));
    actions.append(button);
  };
  // A name is typed in place: Enter or leaving the field saves it, Esc gives up.
  const nameField = (replaced, before, save) => {
    const field = document.createElement("input");
    field.className = "sets-name-field";
    field.maxLength = 200;
    field.value = before;
    field.placeholder = field.ariaLabel = t("Set name");
    replaced.replaceWith(field);
    editName(field, () => field.value.trim(), renderSets, (text) => (text ? save(text) : renderSets()));
    field.addEventListener("blur", () => window.setTimeout(renderSets, 0), { once: true });
    field.focus();
    field.select();
  };
  action(t("New set"), (button) => nameField(button, "", createSet));
  action(t("Open a set file"), () => document.querySelector("#set-file-input").click());
  if (set) {
    action(t("Share the set"), () => shareSet(set));
    action(t("Rename the set"), () => nameField(setsPopover.querySelector('.sets-item[aria-current="true"]'), set.name, (text) => renameSet(set, text)));
    action(t("Delete the set"), () => askConfirm({
      title: t("Delete the set?"),
      text: t("The set “{name}” will be deleted. Its songs stay in the library.", { name: set.name }),
      action: t("Delete"),
      run: () => deleteSet(set),
    }));
  }
  const rows = songSets.length ? [row(null, t("All songs")), ...songSets.map((item) => row(item.set_id, item.name))] : [];
  const divider = document.createElement("div");
  divider.className = "sets-list-divider";
  document.querySelector("#sets-list").replaceChildren(...rows, ...(rows.length ? [divider] : []), actions);
}

function chooseSet(id) {
  chosenSetId = id;
  storeSetting("audio-stems-set", id || "");
  closeSets();
  renderSets();
  renderProjects(libraryProjects);
  const shown = shownProjects(libraryProjects);
  if (shown.length && !shown.some((project) => project.project_id === selectedProjectId)) openProject(shown[0].project_id);
}

async function setsRequest(path, options) {
  try {
    return await requestJson(path, options);
  } catch (error) {
    detailError.textContent = error.message;
    detailError.hidden = false;
    return null;
  } finally {
    if (options.method !== "POST") {  // the server's sets again: a song deleted meanwhile drops out
      await loadSets();
      renderProjects(libraryProjects);
    }
  }
}

async function createSet(name) {
  const set = await setsRequest("/api/v1/sets", { method: "POST", body: JSON.stringify({ name }) });
  if (!set) return;
  songSets.push(set);
  chooseSet(set.set_id);
}

function renameSet(set, name) {
  return setsRequest(`/api/v1/sets/${encodeURIComponent(set.set_id)}`, { method: "PATCH", body: JSON.stringify({ name }) });
}

async function deleteSet(set) {
  await requestJson(`/api/v1/sets/${encodeURIComponent(set.set_id)}`, { method: "DELETE" });
  await loadSets();
  chooseSet(null);
}

function putSetSongs(set) {
  const known = new Set(libraryProjects.map((project) => project.project_id));
  set.project_ids = set.project_ids.filter((id) => known.has(id));  // a song deleted meanwhile is not sent back
  return setsRequest(`/api/v1/sets/${encodeURIComponent(set.set_id)}/songs`, {
    method: "PUT", body: JSON.stringify({ project_ids: set.project_ids }) });
}

function saveSetSongs(set, projectIds) {
  set.project_ids = projectIds;  // at once, so the tabs and marks follow
  renderProjects(libraryProjects);
  return putSetSongs(set);
}

// Sharing (version 31): a .audiostems file with the songs' names, YouTube links and file fingerprints and, if wanted,
// the user's changes (data of the plugins that keep no files: chords, trim, EQ); never audio. The desktop keeps it in
// Music/Exports and shows it, a phone hands it to its «Share».
const sharedWork = () => pluginList.filter((plugin) => plugin.installed && !plugin.storage_mb).map((plugin) => plugin.id);
const pluginDataPath = (projectId, plugin) => `/api/v1/projects/${encodeURIComponent(projectId)}/plugins/${encodeURIComponent(plugin)}`;

async function shareSet(set) {
  closeSets();
  const { setFile, songEntry } = await import("./sets.mjs");
  await askConfirm({
    title: t("Share the set “{name}”?", { name: set.name }),
    text: t("A small file for someone else with Einspila: the songs’ names and YouTube links, no audio. Songs from YouTube download there; your own files they choose themselves."),
    option: t("With my changes: edited chords, trim and EQ"),
    action: t("Share"),
    danger: false,
    run: async () => {
      const plugins = document.querySelector("#confirm-option input").checked ? sharedWork() : [];
      const byId = new Map(libraryProjects.map((project) => [project.project_id, project]));
      const songs = [];
      for (const project of set.project_ids.map((id) => byId.get(id)).filter(Boolean)) {
        const work = {};
        for (const plugin of plugins) {
          const data = (await requestJson(pluginDataPath(project.project_id, plugin)).catch(() => ({}))).data;
          if (data && Object.keys(data).length) work[plugin] = data;
        }
        songs.push(songEntry(project, work));
      }
      await requestJson(`/api/v1/sets/${encodeURIComponent(set.set_id)}/file`, { method: "POST", body: JSON.stringify(setFile(set.name, songs)) });
    },
  });
}

// Opening a received set: a new set of the library's songs that match (the same video, file or search); a YouTube
// song not found is queued, an own file not found is chosen by hand (and checked by its fingerprint). The file's
// changes go into the songs; changes of the user's own are replaced only after a question.
async function openSetFile(file) {
  closeSets();
  const { readSetFile, findSong } = await import("./sets.mjs");
  let shared;
  try {
    shared = readSetFile(await file.text());
  } catch (error) {
    askConfirm({ title: t("The set could not be opened"), danger: false, action: t("OK"),
      text: error.code === "newer" ? t("It was saved by a newer version of Einspila: update the app to open it.")
        : t("This file is not a set of songs from Einspila.") });
    return;
  }
  const before = await requestJson("/api/v1/projects");
  const found = shared.songs.map((song) => findSong(song, before));
  const existed = new Set(found.filter(Boolean).map((project) => project.project_id));
  const queued = shared.songs.map((song, index) => (!found[index] && !song.file ? index : -1)).filter((index) => index >= 0);
  let failed = 0;
  for (let start = 0; start < queued.length; start += 25) {  // the server's default batch limit
    const part = queued.slice(start, start + 25);
    const inputs = part.map((index) => shared.songs[index].youtube || shared.songs[index].query);
    try {
      const created = await requestJson("/api/v1/batches", { method: "POST", body: JSON.stringify(selectedModel ? { inputs, model_name: selectedModel } : { inputs }) });
      const now = await requestJson("/api/v1/projects");
      part.forEach((index, k) => { found[index] = now.find((project) => project.job_id === created.job_ids[k]) || null; });
    } catch (_error) {
      failed += part.length;  // e.g. a build without YouTube
    }
  }
  const set = await requestJson("/api/v1/sets", { method: "POST", body: JSON.stringify({ name: shared.name }) });
  const order = () => [...new Set(found.filter(Boolean).map((project) => project.project_id))];
  set.project_ids = order();
  await requestJson(`/api/v1/sets/${encodeURIComponent(set.set_id)}/songs`, { method: "PUT", body: JSON.stringify({ project_ids: set.project_ids }) });
  const usable = new Set(sharedWork());
  const put = (write) => requestJson(pluginDataPath(write.project, write.plugin), { method: "PUT", body: JSON.stringify({ data: write.data }) }).catch(() => {});
  const writes = [];
  const conflicts = [];
  for (const [index, song] of shared.songs.entries()) {
    const project = found[index]?.project_id;
    for (const [plugin, data] of Object.entries(song.work)) {
      if (!project || !usable.has(plugin)) continue;
      const mine = existed.has(project) ? (await requestJson(pluginDataPath(project, plugin)).catch(() => ({}))).data : null;
      const differs = mine && Object.keys(mine).length && JSON.stringify(mine) !== JSON.stringify(data);
      (differs ? conflicts : writes).push({ project, plugin, data });
    }
  }
  await Promise.all(writes.map(put));
  songSets.push(set);
  await loadProjects();
  chooseSet(set.set_id);
  const songsWithChanges = new Set(conflicts.map((write) => write.project)).size;
  if (songsWithChanges && await askConfirm({
    title: t("Replace your changes?"),
    text: tn(songsWithChanges, "{count} song of the set already has your own changes. Replace them with the ones from the file?",
      "{count} songs of the set already have your own changes. Replace them with the ones from the file?"),
    action: t("Replace"), cancel: t("Keep mine"), danger: false,
  })) await Promise.all(conflicts.map(put));
  if ([...writes, ...conflicts].some((write) => write.project === selectedProjectId)) openProject(selectedProjectId);
  const missing = shared.songs.map((song, index) => ({ song, index })).filter(({ song, index }) => !found[index] && song.file);
  if (!missing.length && !failed) return;
  const failedLine = document.querySelector("#set-files-failed");
  failedLine.hidden = !failed;
  failedLine.textContent = tn(failed, "{count} song from YouTube could not be added.", "{count} songs from YouTube could not be added.");
  document.querySelector("#set-files-list").replaceChildren(...missing.map(({ song, index }) => {
    const row = document.createElement("div");
    row.className = "set-file";
    const title = document.createElement("span");
    title.className = "set-file-title";
    title.textContent = song.name || song.title;
    const name = document.createElement("span");
    name.className = "set-file-name";
    name.textContent = song.file.name;
    const state = document.createElement("p");
    state.className = "set-file-state";
    const choose = document.createElement("button");
    choose.type = "button";
    choose.className = "quiet-button";
    choose.textContent = t("Choose the file");
    choose.addEventListener("click", () => {
      const input = document.querySelector("#set-audio-input");
      input.onchange = async () => {
        const [picked] = input.files;
        input.value = "";
        if (!picked) return;
        choose.disabled = true;
        state.classList.remove("detail-error");
        try {
          if (song.file.hash) {  // the same recording, by the first 16 hex digits of its SHA-256 (as the server names it)
            const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", await picked.arrayBuffer()));
            const hash = [...digest.slice(0, 8)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
            if (hash !== song.file.hash) throw new Error(t("This is another recording: the set expects “{name}”.", { name: song.file.name }));
          }
          state.textContent = t("Uploading “{name}”…", { name: picked.name });
          const query = selectedModel ? `?model_name=${encodeURIComponent(selectedModel)}` : "";
          const response = await fetch(`/api/v1/uploads${query}`, { method: "POST", headers: { "X-Filename": encodeURIComponent(picked.name) }, body: picked });
          const body = await response.json().catch(() => ({}));
          if (!response.ok) throw new Error(tServer(body.error?.message) || t("could not upload"));
          found[index] = (await requestJson("/api/v1/projects")).find((project) => project.job_id === body.job_ids[0]) || null;
          if (found[index]) {
            await Promise.all(Object.entries(song.work).filter(([plugin]) => usable.has(plugin))
              .map(([plugin, data]) => put({ project: found[index].project_id, plugin, data })));
            await loadProjects();  // first: the set keeps only songs the page knows
            await saveSetSongs(set, order());
          }
          state.textContent = t("Added");
          choose.remove();
        } catch (error) {
          state.textContent = error.message;
          state.classList.add("detail-error");
          choose.disabled = false;
        }
      };
      input.click();
    });
    row.append(title, choose, name, state);
    return row;
  }));
  document.querySelector("#set-files-dialog").showModal();
}

document.querySelector("#set-file-input").addEventListener("change", (event) => {
  const [file] = event.target.files;
  event.target.value = "";
  if (file) openSetFile(file).catch((error) => {
    detailError.textContent = error.message;
    detailError.hidden = false;
  });
});

function openSets() {
  renderSets();
  setsPopover.hidden = false;
  setsPopover.style.maxHeight = `${innerHeight - setsPopover.getBoundingClientRect().top - 12}px`;
  setsTrigger.setAttribute("aria-expanded", "true");
}

function closeSets() {
  setsPopover.hidden = true;
  setsTrigger.setAttribute("aria-expanded", "false");
}

const SVG_NS = "http://www.w3.org/2000/svg";

// One filled shape: the peak envelope on top and its mirror below, in a 1024x100 viewBox that the
// browser scales to any width (preserveAspectRatio="none"), so nothing overlaps at any size.
function waveformPath(levels) {
  const step = 1024 / Math.max(1, levels.length);
  const point = (peak, index, sign) => `${((index + 0.5) * step).toFixed(2)} ${(50 + sign * Math.min(1, peak) * 48).toFixed(2)}`;
  const top = levels.map((peak, index) => point(peak, index, -1));
  const bottom = levels.map((peak, index) => point(peak, index, 1)).reverse();
  return `M0 50L${top.join("L")}L1024 50L${bottom.join("L")}Z`;
}

async function drawWaveform(svg, assetId, points = 1024) {
  try {
    const query = points === 1024 ? "" : `?points=${points}`;  // 8192 for the zoom plugin
    const waveform = await requestJson(`/api/v1/assets/${encodeURIComponent(assetId)}/waveform${query}`);
    if (waveform.asset_id !== assetId) return;
    const axis = document.createElementNS(SVG_NS, "line");
    axis.setAttribute("class", "waveform-axis");
    axis.setAttribute("x1", "0");
    axis.setAttribute("y1", "50");
    axis.setAttribute("x2", "1024");
    axis.setAttribute("y2", "50");
    const shape = document.createElementNS(SVG_NS, "path");
    shape.setAttribute("class", "waveform-shape");
    shape.setAttribute("d", waveformPath(waveform.levels));
    svg.replaceChildren(axis, shape);
  } catch (_error) {
    svg.setAttribute("aria-label", t("Waveform unavailable"));
  }
}

// Version 28: an export's WAV, written in a worker so the page does not freeze (seconds for a long song). The
// channels' buffers are handed over, not copied: the rendered AudioBuffer is empty afterwards.
// The song on the lock screen, in the system's media controls and for a headset's buttons: the browser's Media
// Session. A phone app's web view keeps that to itself, so the page tells the app too (AudioStemsMedia). Sent
// when the state or the song changes, or the position is more than 1.5 s from where the last report puts it.
let mediaSent = {};
function reportMedia(title, playing, position, duration, rate) {
  const now = performance.now();
  const expected = mediaSent.position + (mediaSent.playing ? ((now - mediaSent.at) / 1000) * mediaSent.rate : 0);
  if (playing === mediaSent.playing && title === mediaSent.title && rate === mediaSent.rate && Math.abs(position - expected) < 1.5) return;
  mediaSent = { title, playing, position, rate, at: now };
  if ("mediaSession" in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({ title, artist: "Einspila" });
    navigator.mediaSession.playbackState = playing ? "playing" : "paused";
    try {
      navigator.mediaSession.setPositionState({ duration, position: Math.min(position, duration), playbackRate: rate });
    } catch (_error) {
      // a zero duration before the stems load
    }
  }
  if (window.AudioStemsMedia) window.AudioStemsMedia.update(title, playing, position, duration, rate);
}

function stopMedia() {
  mediaSent = {};
  if ("mediaSession" in navigator) {
    navigator.mediaSession.metadata = null;
    navigator.mediaSession.playbackState = "none";
  }
  if (window.AudioStemsMedia) window.AudioStemsMedia.stop();
}

// An action from the system's controls (the Android app calls this too): play, pause, seekto, seekbackward/forward.
window.audioStemsMediaAction = (action, seconds) => {
  const controls = activeControls;
  if (!controls) return;
  const playing = controls.snapshot().playing;
  if ((action === "play" && !playing) || (action === "pause" && playing)) controls.togglePlayback();
  else if (action === "seekto") controls.seekTo(seconds);
  else if (action === "seekbackward") controls.seekBy(-10);
  else if (action === "seekforward") controls.seekBy(10);
};
if ("mediaSession" in navigator) {
  for (const action of ["play", "pause", "seekto", "seekbackward", "seekforward"]) {
    try {
      navigator.mediaSession.setActionHandler(action, (details) => window.audioStemsMediaAction(action, details.seekTime));
    } catch (_error) {
      // an action this browser does not offer
    }
  }
}

function encodeWav(channels, rate) {
  return new Promise((resolve, reject) => {
    const worker = new Worker("wav-worker.mjs", { type: "module" });
    const fail = (message) => { worker.terminate(); reject(new Error(message || "The WAV could not be written")); };
    worker.onmessage = ({ data }) => { worker.terminate(); resolve(data); };
    worker.onerror = (event) => fail(event.message);
    worker.onmessageerror = () => fail();
    worker.postMessage({ channels, rate }, channels.map((channel) => channel.buffer));
  });
}

function cleanupPlayback() {
  saveMixButton.hidden = true;
  stopMedia();
  stopPlugins();
  playbackSetupId += 1;
  if (activeTransport) activeTransport.stop();
  activeTransport = null;
  activeMixer = null;
  activeControls = null;
  if (activeAudioContext && activeAudioContext.state !== "closed") activeAudioContext.close().catch(() => {});
  activeAudioContext = null;
  // Detached <audio> keeps downloading and holds the browser's per-host connections; abort it.
  playbackPanel.querySelectorAll("audio").forEach((audio) => {
    audio.pause();
    audio.removeAttribute("src");
    audio.load();
  });
  playbackPanel.replaceChildren();
  playbackPanel.hidden = true;
  detailControls.replaceChildren();
  detailTransport.replaceChildren();
  detailTime.textContent = "";
  playbackKey = "";
}

const STEM_LABELS = { vocals: "Vocal", drums: "Drums", bass: "Bass", guitar: "Guitar", piano: "Piano", other: "Other", original: "Original" };

// Files of a finished project were removed from disk by hand: say which, and offer to make them again.
function renderMissingFiles(project, missing) {
  const message = document.createElement("p");
  message.className = "playback-message";
  const names = missing.map((asset) => (asset.asset_type === "stem" ? STEM_LABELS[asset.stem_name] || asset.stem_name : t("source audio")));
  message.textContent = t("Files of the project were deleted from the disk: {names}.", { names: names.join(", ") });
  if (project.input_type === "local_file") {  // nothing to download again: the user has the file
    message.textContent += ` ${t("Delete the project and open the file again.")}`;
    playbackPanel.replaceChildren(message);
    playbackPanel.hidden = false;
    return;
  }
  const retry = document.createElement("button");
  retry.type = "button";
  retry.className = "primary-button";
  retry.textContent = t("Separate again");
  retry.addEventListener("click", async () => {
    retry.disabled = true;
    try {
      // The broken project goes (what is left of it too) and the same song is queued again.
      await requestJson(`/api/v1/projects/${encodeURIComponent(project.project_id)}`, { method: "DELETE" });
      const model = project.job.separation_options && project.job.separation_options.model_name;
      const created = await requestJson("/api/v1/batches", {
        method: "POST",
        body: JSON.stringify(model ? { inputs: [project.input_value], model_name: model } : { inputs: [project.input_value] }),
      });
      selectedProjectId = null;
      await loadProjects(created.job_ids[0], created.job_ids);
    } catch (error) {
      message.textContent = error.message;
      retry.disabled = false;
    }
  });
  playbackPanel.replaceChildren(message, retry);
  playbackPanel.hidden = false;
}

const sourceAudio = (project) => project.assets.find((asset) => asset.asset_type === "source_audio" && asset.available);

function renderSeparateAgain(project) {
  const box = document.createElement("div");
  box.className = "separate-again";
  const note = document.createElement("p");
  note.className = "playback-message";
  note.textContent = project.job.status === "cancelled" ? t("Separation cancelled.") : t("The separation failed.");
  const button = document.createElement("button");
  button.type = "button";
  button.className = "primary-button";
  button.dataset.action = "separate";
  button.textContent = t("Separate");
  button.addEventListener("click", async () => {
    button.disabled = true;
    try {
      await requestJson(`/api/v1/projects/${encodeURIComponent(project.project_id)}/separate`, { method: "POST" });
      await loadProjects();
      refreshQueue();
    } catch (error) {
      note.textContent = error.message;
      button.disabled = false;
    }
  });
  box.append(note, button);
  playbackPanel.prepend(box);
}

function renderProject(project) {
  // Re-rendering the same project (tab click, job-finished refresh) must not restart playback;
  // rebuild only when the project or its stem files change.
  const key = `${project.project_id}:${project.assets.map((a) => `${a.asset_id}${a.available ? "" : "?"}`).join(",")}`;
  const rebuild = key !== playbackKey;
  if (rebuild) cleanupPlayback();
  selectedProjectId = project.project_id;
  selectedProjectTitle = projectName(project);
  selectedJobId = project.job.job_id;
  projectEmpty.hidden = true;
  projectDetail.hidden = false;
  if (document.activeElement !== detailTitle) detailTitle.textContent = selectedProjectTitle;  // a poll never undoes typing
  detailTitle.title = selectedProjectTitle;
  markClippedTitle();
  detailError.textContent = tServer(project.job.error_summary || "");
  detailError.hidden = !project.job.error_summary;
  sendReportButton.hidden = project.job.status !== "failed" || !project.job.error_summary || reportedProjects.has(project.project_id);
  deleteProjectButton.dataset.projectId = project.project_id;
  selectedProjectBytes = { disk: project.disk_bytes || 0, shared: project.shared_bytes || 0 };
  detailSize.textContent = formatBytes(selectedProjectBytes.disk + selectedProjectBytes.shared);
  detailSize.title = t("Disk space: source audio and stems");
  if (rebuild) {
    playbackKey = key;
    const missing = project.assets.filter((asset) => !asset.available);
    if (!finishedStates.has(project.job.status)) {
      const known = selectedJobState && selectedJobState.project_id === project.project_id ? selectedJobState : null;
      renderJobProgress(known || { job_status: project.job.status, progress: 0 });
      // Downloaded: one track, «Original», to check it is the right song while it is separated.
      const source = sourceAudio(project);
      if (source) setupProjectPlayback([{ ...source, asset_type: "stem", stem_name: "original" }], ++playbackSetupId, 0, project, true);
    } else if (["cancelled", "failed"].includes(project.job.status) && sourceAudio(project)) {
      // Stopped before its stems: listen to the song and separate it again («Separate»).
      setupProjectPlayback([{ ...sourceAudio(project), asset_type: "stem", stem_name: "original" }], ++playbackSetupId, 0, project, true);
    } else if (project.job.status === "completed" && missing.some((asset) => asset.asset_type === "stem")) {
      renderMissingFiles(project, missing);
    } else {
      setupProjectPlayback(project.assets, ++playbackSetupId, project.start_seconds || 0, project);
    }
  }
  document.querySelectorAll(".project-tab").forEach((tab) => {
    tab.setAttribute("aria-selected", String(tab.dataset.projectId === project.project_id));
  });
}

async function setupProjectPlayback(assets, setupId, startOffset = 0, project = {}, original = false) {
  const stemOrder = ["vocals", "drums", "bass", "guitar", "piano", "other", "original"];
  const stemLabels = STEM_LABELS;
  const stemsByName = new Map(assets.filter((asset) => asset.asset_type === "stem").map((asset) => [asset.stem_name, asset]));
  // Four-stem models have no guitar and piano rows.
  const stems = stemOrder.map((name) => stemsByName.get(name)).filter(Boolean);
  const heading = document.createElement("p");
  heading.className = "playback-message";
  if (!stems.length || stems.some((asset) => !asset.available || (!original && !["wav", "flac"].includes(asset.media_format)))) {
    heading.textContent = t("Synchronized playback needs all stems of the project.");
    playbackPanel.replaceChildren(heading);
    playbackPanel.hidden = false;
    return;
  }

  try {
    const { BufferEngine, MixerSession, SynchronizedTransport, Metronome, PlayheadClock, StretchEngine, countInPlan, snapLoop, formatBpm, metronomeGain, rhythmFound, snapFaderPercent, songTake, tempoAt } = await import("./playback.mjs");
    const projectId = selectedProjectId;
    if (setupId !== playbackSetupId) return;
    const tracks = stems.map((asset) => {
      const audio = document.createElement("audio");
      audio.preload = "metadata";
      // Browsers allow six HTTP/1.1 connections per host, and six buffering stems would take
      // them all; loading stems from the other loopback name keeps API calls responsive.
      const path = `/api/v1/assets/${encodeURIComponent(asset.asset_id)}`;
      const url = new URL(path, window.location.href);
      url.hostname = { "127.0.0.1": "localhost", localhost: "127.0.0.1" }[url.hostname] || url.hostname;
      audio.crossOrigin = "anonymous";
      audio.src = url.href;
      audio.addEventListener("error", () => {
        if (audio.getAttribute("src") === url.href && url.href !== new URL(path, window.location.href).href) audio.src = path;
      }, { once: true });
      audio.setAttribute("aria-label", stemLabels[asset.stem_name]);
      audio.dataset.stem = asset.stem_name;
      return audio;
    });
    const AudioContextClass = window.AudioContext || window.webkitAudioContext;
    if (!AudioContextClass) throw new Error(t("Web Audio is not supported in this browser"));
    // The stems' own rate (both models write 44.1 kHz). At the device's rate (usually 48 kHz) Chrome resamples
    // every <audio> stem on its own and the six no longer add up cleanly: crackle on bright sounds. At 44.1 kHz
    // the mix reaches the output unchanged and is resampled once, as a whole, by the audio output.
    const audioContext = new AudioContextClass({ sampleRate: 44100 });
    // «Master»: every stem (streamed or stretched, both end in its gain node) passes it; the metronome does not.
    const masterGain = audioContext.createGain();
    masterGain.connect(audioContext.destination);
    const gainNodes = tracks.map((audio) => {
      const source = audioContext.createMediaElementSource(audio);
      const gain = audioContext.createGain();
      source.connect(gain);
      gain.connect(masterGain);  // a plugin may put an effect between them (setEffect)
      audio.volume = 1;
      audio.dataset.effectiveGain = "1";
      return gain;
    });
    activeAudioContext = audioContext;
    // A plugin's effect after a stem's volume, before the master (version 22): playback only, the files stay.
    const effects = gainNodes.map(() => null);
    const setEffect = (index, chain) => {
      const gain = gainNodes[index];
      gain.disconnect();
      if (effects[index]) effects[index].output.disconnect();
      effects[index] = chain || null;
      if (chain) {
        gain.connect(chain.input);
        chain.output.connect(masterGain);
      } else gain.connect(masterGain);
    };
    const mixerRowElements = [];
    const waveSvgs = [];
    const stemControls = [];  // the S/M group of each row (stems, then plugin tracks); a plugin's button goes before them
    const pluginTracks = [];  // [{index, name, label, after, row}]: a plugin's own row under a stem (the practice take)
    const mixer = new MixerSession(gainNodes, (values, audible) => {
      tracks.forEach((audio, index) => { audio.dataset.effectiveGain = String(values[index]); });
      mixerRowElements.forEach((row, index) => { row.dataset.silenced = String(!audible[index]); });
      pluginTracks.forEach((track) => { track.row.dataset.silenced = String(!audible[track.index]); });
    });
    activeMixer = mixer;

    const time = detailTime;
    // One playhead layer over the waveform column of all stem rows; it is the position slider
    // for both pointer and keyboard.
    const playheadLayer = document.createElement("div");
    playheadLayer.className = "playhead-layer";
    playheadLayer.dataset.control = "seek";
    playheadLayer.tabIndex = 0;
    playheadLayer.setAttribute("role", "slider");
    playheadLayer.setAttribute("aria-label", t("Playback position"));
    playheadLayer.setAttribute("aria-valuemin", "0");
    playheadLayer.setAttribute("aria-valuemax", "0");
    playheadLayer.setAttribute("aria-valuenow", "0");
    const playhead = document.createElement("span");
    playhead.className = "playhead";
    // The loop: a light band over every stem between its ends (song time).
    const loopRegion = document.createElement("span");
    loopRegion.className = "loop-region";
    loopRegion.hidden = true;
    const pluginLayer = document.createElement("div");
    pluginLayer.className = "plugin-layer";
    playheadLayer.append(pluginLayer, loopRegion, playhead);
    // One screen pixel wide, on whole screen pixels: at 125-150 % scaling a 1px line at a fractional position was
    // drawn one or two pixels wide by turns (it flickered). A transform moves it without a layout.
    const playheadClock = new PlayheadClock();
    let playheadRatio = 0;
    let layerBox = { left: 0, width: 0 };
    const drawPlayhead = () => {
      const scale = window.devicePixelRatio || 1;
      const x = Math.round((layerBox.left + playheadRatio * layerBox.width) * scale) / scale - layerBox.left;
      playhead.style.width = `${1 / scale}px`;
      playhead.style.transform = `translateX(${x}px)`;
    };
    new ResizeObserver(() => {
      const box = playheadLayer.getBoundingClientRect();
      layerBox = { left: box.left + window.scrollX, width: box.width };
      drawPlayhead();
    }).observe(playheadLayer);
    let duration = 0;
    // What the waveforms show, in song time (version 22): the whole song, or a plugin's zoom (view) inside its
    // play range (range: playback stays between its ends, the trim plugin).
    let view = null;
    let range = null;
    const viewListeners = new Set();
    const timeListeners = new Set();
    const visible = () => {
      const outer = { start: range ? range.start : 0, end: range ? Math.min(range.end, duration) : duration };
      if (!view) return outer;
      return { start: Math.max(outer.start, view.start), end: Math.min(outer.end, view.end) };
    };
    let waveWidth = "";
    const drawView = () => {
      const { start, end } = visible();
      if (duration > 0 && end > start) {
        // The waveforms are the whole song, as wide as the zoom makes it, and only moved: a view that follows the
        // playhead moves a ready picture instead of drawing the waveforms again every frame.
        const width = end - start < duration ? `${(duration / (end - start)) * 100}%` : "";
        const shift = start > 0 ? `translateX(${(-start / duration) * 100}%)` : "";
        waveSvgs.forEach((svg) => {
          if (width !== waveWidth) svg.style.width = width;
          svg.style.transform = shift;
        });
        waveWidth = width;
      }
      showLoop(transport.loop);
      updateTime(transport.currentTime, transport.playing, transport.rate);
      viewListeners.forEach((listener) => listener(visible()));
    };
    const formatTime = (seconds) => {
      const safe = Math.max(0, Math.floor(seconds || 0));
      return `${Math.floor(safe / 60)}:${String(safe % 60).padStart(2, "0")}`;
    };
    const updateTime = (seconds, playing = false, rate = 1, notify = false) => {
      const shown = playheadClock.position(seconds, performance.now(), playing, rate);
      // The plugins get the drawn (smooth) position, so a view that follows the playhead moves smoothly too.
      if (notify) timeListeners.forEach((listener) => listener(shown, playing));
      const { start, end } = visible();
      const ratio = end > start ? (shown - start) / (end - start) : 0;
      playhead.style.visibility = ratio < 0 || ratio > 1 ? "hidden" : "";  // zoomed in elsewhere
      playheadRatio = Math.min(1, Math.max(0, ratio));
      drawPlayhead();
      playheadLayer.setAttribute("aria-valuenow", seconds.toFixed(1));
      playheadLayer.setAttribute("aria-valuetext", formatTime(seconds));
      time.textContent = `${formatTime(seconds)} / ${formatTime(duration)}`;
      reportMedia(selectedProjectTitle, playing, seconds, duration, rate);
    };
    const play = document.createElement("button");
    play.type = "button";
    play.className = "transport-button";
    play.dataset.action = "toggle";
    setIcon(play, "play");
    play.setAttribute("aria-label", t("Play"));
    play.title = t("Play");
    const reset = document.createElement("button");
    reset.type = "button";
    reset.className = "transport-button";
    reset.dataset.action = "reset";
    setIcon(reset, "start");
    reset.setAttribute("aria-label", t("To the start and pause"));
    reset.title = t("To the start and pause");
    const countIn = document.createElement("button");
    countIn.type = "button";
    countIn.className = "transport-button";
    countIn.dataset.action = "count-in";
    setIcon(countIn, "countin");
    countIn.setAttribute("aria-label", t("Count-in and play"));
    countIn.title = t("Count-in and play");
    const buttons = document.createElement("div");
    buttons.className = "playback-buttons";
    buttons.append(play, countIn, reset);
    countIn.hidden = original;  // no beats before the stems exist
    const error = document.createElement("span");
    error.className = "playback-error";
    const mixerRows = document.createElement("div");
    mixerRows.className = "mixer-grid";

    const updateTransportButton = (isPlaying) => {
      setIcon(play, isPlaying ? "pause" : "play");
      play.setAttribute("aria-label", isPlaying ? t("Pause") : t("Play"));
      play.title = isPlaying ? t("Pause") : t("Play");
    };
    let selectedStem = 0;
    const selectStem = (index) => {
      selectedStem = Math.min(stems.length - 1, Math.max(0, index));
      mixerRowElements.forEach((row, i) => { row.dataset.selected = String(i === selectedStem); });
    };
    // Metronome: its own bus with a limiter, so a loud click never distorts; the project gain is untouched.
    const metronomeBus = audioContext.createGain();
    const limiter = audioContext.createDynamicsCompressor();
    limiter.threshold.value = -2;
    limiter.ratio.value = 20;
    limiter.attack.value = 0.001;
    limiter.release.value = 0.05;
    metronomeBus.connect(limiter);
    limiter.connect(audioContext.destination);
    const metronome = new Metronome(audioContext, metronomeBus);
    let metronomeOn = false;
    let songTempo = null;  // [[time, bpm], ...] from the analysis, shown next to the metronome
    let noRhythm = false;  // said where the tempo would be: the icon-only button has no room for it
    const bpmLabel = document.createElement("span");
    bpmLabel.className = "metronome-bpm";
    const showTempo = (seconds) => {
      const text = noRhythm ? t("No beat found") : formatBpm(tempoAt(songTempo, seconds), metronome.rate);
      if (bpmLabel.textContent !== text) bpmLabel.textContent = text;  // changes at most every four beats
    };
    const transport = new SynchronizedTransport(tracks, {
      onTimeUpdate: (seconds) => {
        if (range && keepInRange(seconds)) return;
        updateTime(seconds, transport.playing, transport.rate, true);
        showTempo(seconds);
        if (metronomeOn && transport.playing) metronome.update(seconds);
        else metronome.reset();
        metronomeButton.dataset.clicks = String(metronome.clicks);
      },
      onEnded: () => {
        metronome.reset();
        updateTransportButton(false);
      },
      onLoopChange: (loop) => {
        metronome.loop = loop;
        metronome.reset();  // clicks scheduled past the old loop's end
        showLoop(loop);
      },
      beforePlay: () => audioContext.resume(),
      startOffset,
    });
    activeTransport = transport;
    // Out of the range: before it, to its start; past its end, playing stops there and goes back to its start.
    const keepInRange = (seconds) => {
      if (seconds < range.start - 0.05) {
        transport.seek(range.start);
        return true;
      }
      if (seconds >= range.end && transport.playing) {
        transport.pause();
        metronome.reset();
        updateTransportButton(false);
        transport.seek(range.start);
        return true;
      }
      if (seconds > range.end + 0.05) {
        transport.seek(range.end);
        return true;
      }
      return false;
    };
    const showLoop = (loop) => {
      const { start, end } = visible();
      loopRegion.hidden = !loop || !(end > start) || loop.end <= start || loop.start >= end;
      if (loopRegion.hidden) return;
      const from = Math.max(loop.start, start);
      loopRegion.style.left = `${((from - start) / (end - start)) * 100}%`;
      loopRegion.style.width = `${((Math.min(loop.end, end) - from) / (end - start)) * 100}%`;
      loopRegion.dataset.start = String(loop.start);
      loopRegion.dataset.end = String(loop.end);
    };
    const timeAt = (event) => {
      const rect = playheadLayer.getBoundingClientRect();
      const { start, end } = visible();
      return start + Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width)) * (end - start);
    };
    // A drag over the waveforms makes a loop, its ends on the nearest beats. The stems play it decoded (gapless,
    // sample-locked), prepared on the first loop; beats not detected yet are detected then and the loop snaps.
    let loopRequest = 0;
    const makeLoop = async (from, to) => {
      const request = ++loopRequest;
      showLoop(snapLoop(from, to, metronome.beats));
      try { await loadStretch({ plain: true }); } catch (_reason) { showLoop(transport.loop); return; }
      if (request !== loopRequest || setupId !== playbackSetupId) return;
      await transport.setLoop(snapLoop(from, to, metronome.beats));
      if (metronome.beats.length || noRhythm) return;
      const beats = await loadBeats();
      if (beats && request === loopRequest && transport.loop) await transport.setLoop(snapLoop(from, to, beats));
    };
    // The layer covers the whole waveform column, gaps included: a click anywhere there seeks (out of a loop:
    // drops it), a drag of more than 4 px makes a loop, a double click on the loop drops it. By touch (version 33)
    // a tap seeks when the finger lifts, a finger resting 300 ms then moving makes the loop, and a move before that
    // is the zoom's pan or the page's scroll (the same numbers as touchIntent in plugins/zoom).
    let loopDrag = null;
    const clearLoopDrag = () => { if (loopDrag) window.clearTimeout(loopDrag.timer); loopDrag = null; };
    playheadLayer.addEventListener("pointerdown", (event) => {
      if (loopDrag && loopDrag.pointerId !== event.pointerId) {  // a second finger: a pinch (zoom plugin), not a loop
        clearLoopDrag();
        showLoop(transport.loop);
        return;
      }
      if (event.button !== 0 || !(duration > 0)) return;
      playheadLayer.setPointerCapture(event.pointerId);
      loopRequest += 1;  // a loop still being prepared is forgotten
      const touch = event.pointerType === "touch";
      loopDrag = { x: event.clientX, y: event.clientY, from: timeAt(event), moved: false, pointerId: event.pointerId, touch, held: !touch };
      if (!touch) transport.seek(loopDrag.from);
      else loopDrag.timer = window.setTimeout(() => {
        if (!loopDrag) return;
        loopDrag.held = true;
        if (navigator.vibrate) navigator.vibrate(15);  // Android: the loop can start (iOS gives a page no vibration)
      }, 300);
    });
    playheadLayer.addEventListener("pointermove", (event) => {
      if (!loopDrag || !playheadLayer.hasPointerCapture(event.pointerId)) return;
      if (!loopDrag.held) {  // a finger that moves before the hold pans or scrolls: no loop, no seek
        if (Math.hypot(event.clientX - loopDrag.x, event.clientY - loopDrag.y) >= 8) clearLoopDrag();
        return;
      }
      if (!loopDrag.moved && Math.abs(event.clientX - loopDrag.x) < 4) return;
      loopDrag.moved = true;
      const to = timeAt(event);
      showLoop({ start: Math.min(loopDrag.from, to), end: Math.max(loopDrag.from, to) });
    });
    playheadLayer.addEventListener("pointerup", (event) => {
      if (loopDrag && loopDrag.moved) makeLoop(loopDrag.from, timeAt(event));
      else if (loopDrag && loopDrag.touch) transport.seek(loopDrag.from);
      clearLoopDrag();
    });
    // After the hold the finger belongs to the loop: a slant in the drag must not turn into the page's scroll.
    playheadLayer.addEventListener("touchmove", (event) => { if (loopDrag && loopDrag.held) event.preventDefault(); }, { passive: false });
    playheadLayer.addEventListener("pointercancel", () => {
      clearLoopDrag();
      showLoop(transport.loop);
    });
    playheadLayer.addEventListener("dblclick", (event) => {
      if (transport.inLoop(timeAt(event))) transport.setLoop(null, transport.currentTime);
    });

    // A mixer row's left side: the name, S and M, the volume (0-200 %, 100 in the middle); for the stems and the plugins' tracks.
    const mixerLeft = (index, label, icon) => {
      const left = document.createElement("div");
      left.className = "mixer-left";
      const name = document.createElement("span");
      name.className = "mixer-name";
      // On a narrow screen only the first letter shows (CSS), after the icon; the letter is also the stem's hotkey.
      name.innerHTML = `${icon ? iconSvg(icon) : ""}<span class="mixer-label" data-short="${label[0]}">${label}</span>`;
      const switches = document.createElement("div");
      switches.className = "mixer-switches";
      const solo = document.createElement("button");
      solo.type = "button";
      solo.className = "mixer-toggle";
      solo.textContent = "S";
      solo.dataset.control = "solo";
      solo.setAttribute("aria-label", `Solo: ${label}`);
      solo.setAttribute("aria-pressed", "false");
      solo.addEventListener("click", () => {
        const selected = solo.getAttribute("aria-pressed") !== "true";
        solo.setAttribute("aria-pressed", String(selected));
        mixer.setSolo(index, selected);
      });
      const mute = document.createElement("button");
      mute.type = "button";
      mute.className = "mixer-toggle";
      mute.textContent = "M";
      mute.dataset.control = "mute";
      mute.setAttribute("aria-label", `Mute: ${label}`);
      mute.setAttribute("aria-pressed", "false");
      mute.addEventListener("click", () => {
        const muted = mute.getAttribute("aria-pressed") !== "true";
        mute.setAttribute("aria-pressed", String(muted));
        mixer.setMute(index, muted);
      });
      switches.append(solo, mute);
      stemControls[index] = switches;
      const fader = document.createElement("div");
      fader.className = "mixer-fader";
      const gain = document.createElement("input");
      gain.type = "range";
      gain.min = "0";
      gain.max = "200";
      gain.step = "1";
      gain.value = "100";
      // Filled part of the custom track, as a share of the 0-200 % range.
      const showFill = () => gain.style.setProperty("--fill", `${Number(gain.value) / 2}%`);
      showFill();
      gain.dataset.control = "gain";
      gain.tabIndex = -1; // volume is mouse-only; arrow keys belong to the global hotkeys
      gain.setAttribute("aria-label", t("{stem} volume", { stem: label }));
      gain.addEventListener("input", () => {
        const percent = snapFaderPercent(Number(gain.value));
        gain.value = String(percent);
        showFill();
        mixer.setGain(index, percent / 100);
      });
      fader.append(gain);
      const heading = document.createElement("div");
      heading.className = "mixer-heading";
      heading.append(name, switches);
      left.append(heading, fader);
      return { left, switches };
    };
    stems.forEach((asset, index) => {
      const row = document.createElement("div");
      row.className = "mixer-row";
      mixerRowElements.push(row);
      row.addEventListener("pointerdown", () => selectStem(index));
      // Explicit rows: the playhead layer spans all stem rows, which would push auto-placed rows down.
      row.style.gridRow = String(index + 1);
      row.dataset.stem = asset.stem_name;
      const label = stemLabels[asset.stem_name] || asset.stem_name;
      const { left } = mixerLeft(index, label, transportIcons[asset.stem_name] ? asset.stem_name : null);
      const wave = document.createElement("div");
      wave.className = "mixer-waveform";
      const waveSvg = document.createElementNS(SVG_NS, "svg");
      waveSvg.setAttribute("class", "waveform-preview");
      waveSvg.setAttribute("viewBox", "0 0 1024 100");
      waveSvg.setAttribute("preserveAspectRatio", "none");
      waveSvg.setAttribute("role", "img");
      waveSvg.setAttribute("aria-label", t("Waveform: {stem}", { stem: stemLabels[asset.stem_name] }));
      wave.append(waveSvg);
      waveSvgs.push(waveSvg);
      if (!original) drawWaveform(waveSvg, asset.asset_id);  // none for the source audio (WAV/FLAC only)
      row.append(left, wave);
      mixerRows.append(row);
    });

    // The master volume in the header over the mixer column: 0-100 % for the whole mix, remembered for this project.
    const masterRow = document.createElement("div");
    masterRow.className = "mixer-master";  // not a .mixer-row: the stem rows are counted and selected by that class
    const masterName = document.createElement("span");
    masterName.className = "mixer-name";
    masterName.innerHTML = iconSvg("speaker");  // the fader carries the name «Master volume»
    const masterFader = document.createElement("div");
    masterFader.className = "mixer-fader master-fader";
    const master = document.createElement("input");
    master.type = "range";
    master.min = "0";
    master.max = "200";
    master.step = "1";
    master.dataset.control = "master-volume";
    master.tabIndex = -1;
    master.setAttribute("aria-label", t("Master volume"));
    const masterKey = `audio-stems-master-volume:${projectId}`;
    let savedMaster = "100";
    try { savedMaster = localStorage.getItem(masterKey) || "100"; } catch (_error) { /* storage blocked */ }
    master.value = savedMaster;
    const applyMaster = () => {
      masterGain.gain.value = Number(master.value) / 100;
      master.style.setProperty("--fill", `${Number(master.value) / 2}%`);
      playbackPanel.dataset.masterGain = String(Number(master.value) / 100);  // the AudioParam is float32
    };
    applyMaster();
    master.addEventListener("input", () => {
      applyMaster();
      storeSetting(masterKey, master.value);
    });
    masterFader.append(master);
    masterRow.append(masterName, masterFader);

    let countInTimer = null;
    const cancelCountIn = () => {
      window.clearTimeout(countInTimer);
      countInTimer = null;
      countIn.removeAttribute("aria-pressed");
      metronome.reset();  // drops the count-in clicks that have not sounded yet
    };
    const togglePlayback = async () => {
      error.textContent = "";
      if (countInTimer !== null) {  // Space or ▶ during the count-in stops it
        cancelCountIn();
        return;
      }
      if (transport.playing) {
        transport.pause();
        metronome.reset();
        updateTransportButton(false);
        return;
      }
      if (decodedReady) {
        await decodedReady;
        if (setupId !== playbackSetupId) return;
      }
      try {
        await transport.play();
        updateTransportButton(transport.playing);
      } catch (_reason) {
        updateTransportButton(false);
        error.textContent = t("The browser did not allow all stems to start. Press ▶ again.");
      }
    };
    play.addEventListener("click", togglePlayback);
    reset.addEventListener("click", () => {
      if (countInTimer !== null) cancelCountIn();
      transport.stop();
      metronome.reset();
      updateTransportButton(false);
    });

    // Footer under the tracks: the metronome and its volume.
    const footer = document.createElement("div");
    footer.className = "project-footer";
    const pluginFooter = document.createElement("div");
    pluginFooter.className = "plugin-footer";  // the plugins' buttons: a row of their own under the footer
    const lanes = document.createElement("div");
    lanes.className = "plugin-lanes";  // the plugins' rows over the stems (the chords), in the waveform column
    const metronomeButton = document.createElement("button");
    metronomeButton.type = "button";
    metronomeButton.className = "footer-toggle metronome-toggle";
    metronomeButton.setAttribute("aria-pressed", "false");
    setIcon(metronomeButton, "metronome");
    // Icon only: the name (and the analysis progress, also shown as the fill) is the tooltip.
    const nameMetronome = (text) => {
      metronomeButton.title = text;
      metronomeButton.setAttribute("aria-label", text);
    };
    nameMetronome(t("Metronome"));
    const volumeWrap = document.createElement("div");
    volumeWrap.className = "mixer-fader footer-fader";
    const volume = document.createElement("input");
    volume.type = "range";
    volume.min = "0";
    volume.max = "100";
    volume.step = "1";
    volume.dataset.control = "metronome-volume";
    volume.tabIndex = -1;
    volume.setAttribute("aria-label", t("Metronome volume"));
    let savedVolume = "50";
    try { savedVolume = localStorage.getItem("audio-stems-metronome-volume") || "50"; } catch (_error) { /* storage blocked */ }
    volume.value = savedVolume;
    const showVolume = () => {
      volume.style.setProperty("--fill", `${volume.value}%`);
      metronomeBus.gain.value = metronomeGain(volume.value);
    };
    showVolume();
    volume.addEventListener("input", () => {
      showVolume();
      storeSetting("audio-stems-metronome-volume", volume.value);
    });
    volumeWrap.append(volume);

    // Speed 25-150 % in 5 % steps, pitch kept. The first change decodes the stems (about half a GB for
    // a 4-minute song, released with the project) and plays them through Signalsmith Stretch.
    const speedWrap = document.createElement("div");
    speedWrap.className = "footer-speed";
    const slower = document.createElement("span");
    slower.className = "speed-end";
    slower.innerHTML = iconSvg("snail");
    const faster = document.createElement("span");
    faster.className = "speed-end";
    faster.innerHTML = iconSvg("rabbit");
    const speedFader = document.createElement("div");
    speedFader.className = "mixer-fader speed-fader";
    const speed = document.createElement("input");
    speed.type = "range";
    speed.min = "25";
    speed.max = "150";
    speed.step = "5";
    speed.value = "100";
    speed.dataset.control = "speed";
    speed.tabIndex = -1;
    speed.setAttribute("aria-label", t("Playback speed"));
    const speedValue = document.createElement("span");  // a tooltip over the thumb (hover, drag, preparing)
    speedValue.className = "footer-speed-value";
    speedValue.setAttribute("aria-hidden", "true");  // the slider itself reports its value
    const scale = document.createElement("div");
    scale.className = "speed-scale";
    scale.setAttribute("aria-hidden", "true");
    scale.innerHTML = [25, 100, 150].map((value) => `<span style="left: ${((value - 25) / 125) * 100}%">${value}%</span>`).join("");
    speedFader.append(scale, speed, speedValue);
    speedWrap.append(slower, speedFader, faster);
    let stretchLoading = null;
    let exactLoading = null;  // practice: the decoded stems for the exact engine
    // Practice (version 31): takes played by the decoded engines like stems, {buffer, output, handles: engine → handle}.
    const along = new Set();
    const attachAlong = async (entry) => {
      for (const engine of [transport.exact, transport.stretch]) {
        if (!engine || entry.handles.has(engine)) continue;
        const handle = await engine.add(entry.buffer, entry.output);
        if (along.has(entry)) entry.handles.set(engine, handle);
        else engine.remove(handle);  // stopped meanwhile
      }
    };
    // A take's run at the engine's rate, `frames` long: resampled when it was saved at another rate, and if it was
    // recorded at another speed, stretched by the same stretch as the stems, so its pitch is kept.
    const stretchOffline = async (samples, runRate, frames, stretched) => {
      const rate = audioContext.sampleRate;
      if (runRate !== rate) {
        const offline = new OfflineAudioContext(1, Math.max(1, Math.round(samples.length * rate / runRate)), rate);
        const buffer = offline.createBuffer(1, samples.length, runRate);
        buffer.copyToChannel(samples, 0);
        const source = offline.createBufferSource();
        source.buffer = buffer;
        source.connect(offline.destination);
        source.start(0);
        samples = (await offline.startRendering()).getChannelData(0);
        if (!stretched) return samples;
      }
      const { default: createStretch } = await import("./vendor/signalsmith-stretch-1.3.2.mjs");
      const offline = new OfflineAudioContext(1, frames, rate);
      const node = await createStretch(offline);
      await node.addBuffers([samples]);
      node.schedule({ outputTime: 0, active: true, input: 0, rate: samples.length / frames });
      node.connect(offline.destination);
      return (await offline.startRendering()).getChannelData(0);
    };
    // plain: without AudioWorklet (a page over http from another device) the decoded mode plays at 100 % only.
    const loadStretch = ({ plain = false } = {}) => {
      stretchLoading = stretchLoading || (async () => {
        if (!audioContext.audioWorklet && !plain) throw new Error(t("over http from another device the browser does not allow it, only on this computer or over https"));
        // Three steps per stem (downloaded, decoded, handed to its node), shown as a fill on the block.
        let steps = 0;
        const step = () => {
          steps += 1;
          const percent = Math.round((steps / (3 * tracks.length)) * 100);
          speedWrap.style.setProperty("--job-progress", `${percent}%`);
          speedValue.textContent = t("preparing {percent}%", { percent });
        };
        speedWrap.dataset.loading = "true";
        speedWrap.style.setProperty("--job-progress", "0%");
        speedValue.textContent = t("preparing {percent}%", { percent: 0 });
        const decoded = await Promise.all(tracks.map(async (audio) => {
          const response = await fetch(audio.currentSrc || audio.src);
          const data = await response.arrayBuffer();
          step();
          const buffer = await audioContext.decodeAudioData(data);
          step();
          return buffer;
        }));
        if (audioContext.audioWorklet) {
          const { default: createStretch } = await import("./vendor/signalsmith-stretch-1.3.2.mjs");
          transport.stretch = await StretchEngine.create(audioContext, createStretch, decoded, gainNodes, step);
          for (const entry of along) await attachAlong(entry);
        } else {
          transport.stretch = new BufferEngine(audioContext, decoded, gainNodes);
          speed.disabled = true;
          speedWrap.title = t("Speed change: only on this computer or over https");
        }
        delete speedWrap.dataset.loading;
        speedWrap.style.removeProperty("--job-progress");
      })().catch((reason) => {
        stretchLoading = null;
        delete speedWrap.dataset.loading;
        speedWrap.style.removeProperty("--job-progress");
        error.textContent = t("Could not turn on the speed change: {error}", { error: reason.message });
        throw reason;
      });
      return stretchLoading;
    };
    const showSpeed = () => {
      speed.style.setProperty("--fill", `${((Number(speed.value) - 25) / 125) * 100}%`);
      speedFader.style.setProperty("--share", String((Number(speed.value) - 25) / 125));
      if (!speedWrap.dataset.loading) speedValue.textContent = `${speed.value}%`;
    };
    const applySpeed = async () => {
      showSpeed();
      const rate = Number(speed.value) / 100;
      if (rate !== 1 && !transport.stretch) {
        try { await loadStretch(); } catch (_reason) { speed.value = "100"; showSpeed(); return; }
        if (setupId !== playbackSetupId) return;
      }
      const target = Number(speed.value) / 100;  // the fader may have moved while loading
      metronome.reset();  // clicks already scheduled were timed for the old speed
      metronome.rate = target;
      showTempo(transport.currentTime);  // the tempo heard at the new speed
      await transport.setPlaybackRate(target);
      speedWrap.dataset.engine = transport.stretching ? "stretch" : "stream";
      showSpeed();
    };
    speed.addEventListener("input", applySpeed);
    speed.addEventListener("dblclick", () => {
      speed.value = "100";
      applySpeed();
    });
    showSpeed();

    // Decoded playback on iPhone and iPad (Safari resumes streamed stems one after another, so they drift apart
    // after a pause; iPadOS reports itself as a Mac with touch) or with ?engine=decoded anywhere: the decoded
    // stems through the stretch engine at every speed, all on the AudioContext clock. Prepared at once; ▶ and ▶4
    // wait for it; if it fails the stems stream as usual. Only the trial parameter keeps the "ready in N s" note.
    const decodedNote = document.createElement("p");
    decodedNote.className = "playback-message decoded-note";
    let decodedReady = null;
    const decodedTrial = new URLSearchParams(location.search).get("engine") === "decoded";
    const apple = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
    if (decodedTrial || apple) {
      const started = performance.now();
      decodedNote.textContent = decodedTrial ? t("Decoded mode: preparing…") : t("Preparing stems…");
      decodedReady = loadStretch({ plain: true }).then(() => {
        if (setupId !== playbackSetupId) return;
        transport.alwaysStretch = true;
        if (!transport.playing) transport.seek(transport.currentTime);  // the engine takes the paused position
        speedWrap.dataset.engine = "stretch";
        if (decodedTrial) decodedNote.textContent = t("Decoded mode: ready in {seconds} s", { seconds: formatDecimal((performance.now() - started) / 1000) });
        else {
          decodedNote.textContent = "";  // the panel may be rebuilt later: an empty note is not put back
          decodedNote.remove();
        }
      }).catch(() => {
        decodedReady = null;
        decodedNote.textContent = t("Decoded mode did not start: the stems play as usual.");
      });
    }

    // «Improve quality»: the worker separates the song again with the best model while this project
    // keeps playing; when the new stems are ready the player switches to them at the same position.
    const upgradeButton = document.createElement("button");
    upgradeButton.type = "button";
    upgradeButton.className = "footer-toggle footer-upgrade";
    upgradeButton.dataset.action = "upgrade";
    upgradeButton.innerHTML = `${iconSvg("sparkles")}<span></span>`;
    const upgradeText = upgradeButton.querySelector("span");
    // A refused press (this phone lacks the memory, say) is told above the button, for three seconds.
    const upgradeWrap = document.createElement("span");
    upgradeWrap.className = "upgrade-wrap";
    const upgradeMessage = document.createElement("span");
    upgradeMessage.className = "upgrade-message";
    upgradeMessage.setAttribute("role", "alert");
    upgradeMessage.hidden = true;
    upgradeWrap.append(upgradeMessage, upgradeButton);
    let upgradeMessageTimer = 0;
    const upgradeCancel = document.createElement("button");  // only while the upgrade waits or runs
    upgradeCancel.type = "button";
    upgradeCancel.className = "icon-button upgrade-cancel";
    upgradeCancel.dataset.action = "cancel-upgrade";
    upgradeCancel.setAttribute("aria-label", t("Cancel the improvement"));
    upgradeCancel.title = t("Cancel the improvement");
    upgradeCancel.innerHTML = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M18 6 6 18"/><path d="m6 6 12 12"/></svg>';
    upgradeCancel.hidden = true;
    let upgradeStatus = "none";
    upgradeCancel.addEventListener("click", () => cancelTask({ kind: "upgrade", project_id: projectId, title: selectedProjectTitle, status: upgradeStatus }));
    const showUpgrade = (state) => {
      const busy = state.status === "queued" || state.status === "running";
      upgradeStatus = state.status;
      upgradeCancel.hidden = !busy;
      upgradeButton.disabled = Boolean(state.best) || busy;
      if (busy) upgradeButton.dataset.analyzing = "true";
      else delete upgradeButton.dataset.analyzing;
      // Only while it runs: an inline value outlives the stylesheet's «not analysing → 0 %», so a project upgraded
      // here kept a full fill on its finished button while one separated with the best model had none.
      if (busy) upgradeButton.style.setProperty("--job-progress", `${Math.round((state.progress || 0) * 100)}%`);
      else upgradeButton.style.removeProperty("--job-progress");
      const left = state.eta_seconds !== null && state.eta_seconds !== undefined ? ` · ${t("{time} left", { time: formatMinutes(state.eta_seconds) })}` : "";
      const icon = state.best ? "check" : "sparkles";  // done: a check mark instead of the sparkles
      if (upgradeButton.dataset.icon !== icon) {
        upgradeButton.dataset.icon = icon;
        upgradeButton.querySelector("svg").outerHTML = iconSvg(icon);
      }
      if (state.best) upgradeText.textContent = t("Improved separation quality");
      else if (state.status === "queued") upgradeText.textContent = `${t("Improvement queued")}${left}`;
      else if (state.status === "running") upgradeText.textContent = `${t("Improving")} · ${Math.round(state.progress * 100)}%${left}`;
      else upgradeText.textContent = `${t("Improve quality")}${state.estimate_seconds ? ` · ${formatMinutes(state.estimate_seconds)}` : ""}`;
    };
    const followUpgrade = async (state) => {
      while (state.status === "queued" || state.status === "running") {
        showUpgrade(state);
        await new Promise((resolve) => window.setTimeout(resolve, 1000));
        if (setupId !== playbackSetupId) return;
        state = await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/upgrade`);
        if (setupId !== playbackSetupId) return;
      }
      showUpgrade(state);
      if (state.status === "failed") error.textContent = tServer(state.error) || t("Could not improve the quality");
      if (state.status === "done" && state.best) {
        pendingResume = activeControls ? activeControls.snapshot() : null;
        await openProject(projectId);  // new stem files: the player is rebuilt on them
      }
    };
    const followSafely = (state) => followUpgrade(state).catch((reason) => {
      error.textContent = reason.message;
      upgradeButton.disabled = false;
    });
    upgradeButton.addEventListener("click", async () => {
      upgradeButton.disabled = true;
      try {
        await followSafely(await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/upgrade`, { method: "POST" }));
      } catch (reason) {
        upgradeMessage.textContent = reason.message;
        upgradeMessage.hidden = false;
        window.clearTimeout(upgradeMessageTimer);
        upgradeMessageTimer = window.setTimeout(() => { upgradeMessage.hidden = true; }, 3000);
        upgradeButton.disabled = false;
      }
    });
    const upgrade = project.upgrade || { status: "none", best: false };
    showUpgrade(upgrade);
    upgradeWrap.hidden = !project.upgrade;
    if (upgrade.status === "queued" || upgrade.status === "running") followSafely(upgrade);

    footer.append(metronomeButton, bpmLabel, volumeWrap, upgradeWrap, upgradeCancel, speedWrap);

    const setMetronome = (on) => {
      metronomeOn = on;
      metronomeButton.setAttribute("aria-pressed", String(on));
      if (!on) metronome.reset();
    };
    // Beats are detected on the first use only (it takes about half a minute), with progress on the button.
    let beatsRequest = null;
    let beatsResult = null;  // beats, bar starts and tempo, for the plugins
    const loadBeats = () => {
      beatsRequest = beatsRequest || (async () => {
        let state = await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/beats`, { method: "POST" });
        while (state.status === "queued" || state.status === "running") {
          if (setupId !== playbackSetupId) return null;
          metronomeButton.dataset.analyzing = "true";
          metronomeButton.style.setProperty("--job-progress", `${Math.round(state.progress * 100)}%`);
          nameMetronome(`${t("Metronome")} · ${Math.round(state.progress * 100)}%`);
          await new Promise((resolve) => window.setTimeout(resolve, 1000));
          state = await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/beats`);
        }
        delete metronomeButton.dataset.analyzing;
        metronomeButton.style.removeProperty("--job-progress");
        nameMetronome(t("Metronome"));
        if (state.status !== "done") throw new Error(tServer(state.error) || t("Could not find the beats"));
        if (!rhythmFound(state.result)) {
          setMetronome(false);
          nameMetronome(t("No beat found"));
          noRhythm = true;
          showTempo(transport.currentTime);
          metronomeButton.disabled = volume.disabled = countIn.disabled = true;
          return null;
        }
        beatsResult = state.result;
        metronome.setBeats(state.result.beats);
        songTempo = state.result.tempo && state.result.tempo.length ? state.result.tempo : [[0, state.result.bpm]];
        showTempo(transport.currentTime);
        return state.result.beats;
      })().catch((reason) => {
        beatsRequest = null;
        delete metronomeButton.dataset.analyzing;
        metronomeButton.style.removeProperty("--job-progress");
        nameMetronome(t("Metronome"));
        error.textContent = reason.message;
        setMetronome(false);
        return null;
      });
      return beatsRequest;
    };
    countIn.addEventListener("click", async () => {
      if (countInTimer !== null || transport.playing) {
        await togglePlayback();  // a second press stops, like ▶
        return;
      }
      if (decodedReady) await decodedReady;  // the clicks are timed for a start that will not wait
      const beats = metronome.beats.length ? metronome.beats : await loadBeats();
      if (!beats || setupId !== playbackSetupId) return;
      await audioContext.resume();
      const plan = countInPlan(beats, transport.currentTime, audioContext.currentTime + 0.05, 4, transport.rate);
      if (!plan) return;
      plan.clicks.forEach((when) => metronome.click(when));
      metronomeButton.dataset.clicks = String(metronome.clicks);
      countIn.setAttribute("aria-pressed", "true");
      // Without the metronome only these four clicks sound; with it, it carries on from the song's beats.
      countInTimer = window.setTimeout(async () => {
        countInTimer = null;
        countIn.removeAttribute("aria-pressed");
        await togglePlayback();
      }, Math.max(0, (plan.audioStart - audioContext.currentTime) * 1000));
    });
    metronomeButton.addEventListener("click", async () => {
      if (metronomeOn) {
        setMetronome(false);
        return;
      }
      setMetronome(true);
      await loadBeats();
    });
    let positioned = false;
    tracks.forEach((audio) => audio.addEventListener("loadedmetadata", () => {
      if (transport.duration > 0) {
        duration = transport.duration;
        playheadLayer.setAttribute("aria-valuemax", duration.toFixed(1));
        drawView();  // the plugins learn the length here
        // Once all stems know their length, move them past the leading silence.
        if (!positioned) {
          positioned = true;
          const resume = pendingResume && pendingResume.projectId === projectId ? pendingResume : null;
          pendingResume = null;
          transport.seek(resume ? resume.position : 0);
          if (resume) restore(resume);
        } else {
          updateTime(transport.currentTime);
        }
      }
    }));
    detailControls.replaceChildren(masterRow);
    detailTransport.replaceChildren(buttons);
    // Grid rows in order: each stem, then the plugin tracks under it; the playhead layer covers them all.
    const layoutRows = () => {
      let line = 0;
      mixerRowElements.forEach((row, index) => {
        row.style.gridRow = String(++line);
        pluginTracks.filter((track) => track.after === index && !track.row.hidden).forEach((track) => { track.row.style.gridRow = String(++line); });
      });
      playheadLayer.style.gridRow = `1 / span ${line}`;
    };
    // Version 26: the mix as heard now, rendered (not played) at 100 % speed from 0:00 to the end and kept as FLAC in
    // Music/Exports/ (the folder opens on the computer): every stem through its volume and S/M, a plugin's effect
    // (rebuilt by the chain's build(context); one without it is left out) and the master; a plugin's track `track`
    // sounds `parts` ([{from, to, samples}] in song seconds). kind "raw": that track alone as recorded, at 100 % and
    // without its effect, named with its mix's `number`. One gain keeps the peak under 0 dBFS. `show` false: the folder
    // does not open. Returns {name, number} of the saved file.
    const exportMix = async ({ kind, track, parts = [], number = null, show = true }) => {
      const rate = audioContext.sampleRate, raw = kind === "raw";
      const offline = new OfflineAudioContext(2, Math.max(1, Math.ceil(duration * rate)), rate);
      const out = offline.createGain();
      out.gain.value = raw ? 1 : Number(master.value) / 100;
      out.connect(offline.destination);
      const into = (index) => {
        const gain = offline.createGain();
        gain.gain.value = raw ? 1 : mixer.gainNodes[index].gain.value;
        const effect = !raw && effects[index] && effects[index].build ? effects[index].build(offline) : null;
        if (effect) {
          gain.connect(effect.input);
          effect.output.connect(out);
        } else gain.connect(out);
        return gain;
      };
      if (!raw) {
        const buffers = await (exactLoading || Promise.all(tracks.map(async (audio) => {
          const response = await fetch(audio.currentSrc || audio.src);
          return audioContext.decodeAudioData(await response.arrayBuffer());
        })));
        buffers.forEach((buffer, index) => {
          const source = offline.createBufferSource();
          source.buffer = buffer;
          source.connect(into(index));
          source.start(0);
        });
      }
      if (parts.length) {
        const input = into(track);
        for (const part of parts) {
          if (!(part.to > part.from) || !part.samples.length) continue;
          const buffer = offline.createBuffer(1, part.samples.length, Math.round(part.samples.length / (part.to - part.from)));
          buffer.copyToChannel(part.samples, 0);
          const source = offline.createBufferSource();
          source.buffer = buffer;
          source.connect(input);
          source.start(Math.max(0, part.from), Math.max(0, -part.from));
        }
      }
      const rendered = await offline.startRendering();
      const body = await encodeWav([rendered.getChannelData(0), rendered.getChannelData(1)], rate);
      const query = new URLSearchParams({ kind: raw ? "raw" : "mix", show: String(show) });
      if (number) query.set("number", number);
      return requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/exports?${query}`, {
        method: "POST", body, headers: { "Content-Type": "audio/wav" } });
    };
    // The phone has no folder to open: the mix as heard is saved there by a button of its own (the app confirms it)
    if (onPhone && !original) {
      saveMixButton.hidden = false;
      saveMixButton.onclick = async () => {
        saveMixButton.disabled = true;
        try {
          // pressed before the stems loaded: their length is still 0, and the mix would be empty
          for (let i = 0; !(duration > 0) && i < 100 && setupId === playbackSetupId; i++) await new Promise((resolve) => window.setTimeout(resolve, 100));
          if (!(duration > 0) || setupId !== playbackSetupId) return;
          await exportMix({ kind: "mix" });
        } catch (error) {
          detailError.textContent = error.message;
          detailError.hidden = false;
        } finally {
          saveMixButton.disabled = false;
        }
      };
    }
    const trackListeners = new Set();
    // A plugin's track (version 24): a mixer row under stem `after` with the stems' controls; its sound goes into
    // `input`, then its volume, S and M, a plugin's effect (EQ) and the master. Hotkeys select stems only.
    const addTrack = ({ name, label, after = stems.length - 1 }) => {
      const gain = audioContext.createGain();
      gain.connect(masterGain);
      effects.push(null);
      const index = mixer.add(gain);
      const row = document.createElement("div");
      row.className = "mixer-row plugin-track";
      row.dataset.track = name;
      const { left } = mixerLeft(index, label, null);
      const wave = document.createElement("div");
      wave.className = "mixer-waveform";
      row.append(left, wave);
      const track = { index, name, label, after, row };
      pluginTracks.push(track);
      mixerRows.insertBefore(row, playheadLayer.parentNode === mixerRows ? playheadLayer : null);
      layoutRows();
      mixer.apply();
      trackListeners.forEach((callback) => callback({ index, name, label }));
      return {
        index, row, left, wave, input: gain,
        place: (stem) => {  // under another stem; -1 hides the row (its solo is dropped, so it never silences the song)
          row.hidden = stem < 0;
          if (stem >= 0) track.after = stem;
          if (row.hidden && mixer.solos[index]) {
            row.querySelector('[data-control="solo"]').setAttribute("aria-pressed", "false");
            mixer.setSolo(index, false);
          }
          layoutRows();
        },
        remove: () => {
          row.remove();
          gain.disconnect();
          mixer.setSolo(index, false);
          mixer.setMute(index, true);
          pluginTracks.splice(pluginTracks.indexOf(track), 1);
          layoutRows();
        },
      };
    };
    layoutRows();
    mixerRows.append(playheadLayer);
    if (original) playbackPanel.replaceChildren(error, mixerRows, ...tracks);  // metronome, upgrade, speed: with the stems
    else playbackPanel.replaceChildren(error, lanes, mixerRows, footer, pluginFooter, ...tracks);
    if (decodedNote.textContent) mixerRows.after(decodedNote);
    playbackPanel.hidden = false;
    selectStem(0);
    // After an upgrade the new player picks up where the old one was.
    const restore = async (resume) => {
      if (resume.speed !== speed.value) {
        speed.value = resume.speed;
        await applySpeed();
      }
      if (resume.metronome) {
        setMetronome(true);
        await loadBeats();
      }
      if (resume.playing && setupId === playbackSetupId) await togglePlayback();
    };
    activeControls = {
      snapshot: () => ({ projectId, position: transport.currentTime, playing: transport.playing, speed: speed.value, metronome: metronomeOn }),
      togglePlayback,
      seekBy: (seconds) => transport.seek(transport.currentTime + seconds),
      seekTo: (seconds) => (transport.loop ? transport.setLoop(null, seconds) : transport.seek(seconds)),  // Home drops a loop
      dropLoop: () => { if (transport.loop) transport.setLoop(null, transport.currentTime); },
      cycleSelection: (step) => selectStem((selectedStem + step + stems.length) % stems.length),
      selectStemByName: (name) => {
        const index = stems.findIndex((asset) => asset.stem_name === name);
        if (index >= 0) selectStem(index);
      },
      press: (control) => mixerRowElements[selectedStem].querySelector(`[data-control="${control}"]`).click(),
      toStartAndPause: () => reset.click(),
      nudgeGain: (step) => {  // through the slider's own input handler: the same 0-200 % range and 100 % snap
        const gain = mixerRowElements[selectedStem].querySelector('[data-control="gain"]');
        gain.value = String(Number(gain.value) + step);
        gain.dispatchEvent(new Event("input"));
      },
      nudgeMaster: (step) => {  // the slider clamps to 0-200 % and its input handler stores the value
        master.value = String(Number(master.value) + step);
        master.dispatchEvent(new Event("input"));
      },
    };
    tracks.forEach((audio) => audio.load());
    if (!original) {
      startPlugins({
        projectId, footer: pluginFooter, lanes, overlay: pluginLayer, timeline: playheadLayer, waves: mixerRows, stemControls, audioContext, setEffect, viewListeners, timeListeners,
        addTrack, trackListeners, tracks: () => pluginTracks.map(({ index, name, label }) => ({ index, name, label })),
        stems: stems.map((asset) => ({ name: asset.stem_name, label: stemLabels[asset.stem_name] || asset.stem_name })),
        duration: () => duration,
        position: () => transport.currentTime,
        playing: () => transport.playing,
        seek: (seconds) => transport.seek(seconds),
        view: visible,
        setView: (next) => { view = next; drawView(); },
        range: () => range,
        setRange: (next) => {
          range = next;
          drawView();
          if (range) keepInRange(transport.currentTime);
        },
        dropLoop: () => activeControls?.dropLoop(),
        beats: async () => { await loadBeats(); return beatsResult; },
        detailedWaveforms: () => Promise.all(stems.map((asset, index) => drawWaveform(waveSvgs[index], asset.asset_id, 8192))),
        levels: async (index) => (await requestJson(`/api/v1/assets/${encodeURIComponent(stems[index].asset_id)}/waveform?points=8192`)).levels,
        // Practice (version 24): the stems through the decoded engine, whose time is on the AudioContext clock.
        // At 100 % the decoded stems as they are (the stretch engine smears note starts); other speeds stretch.
        precise: async () => {
          exactLoading = exactLoading || Promise.all(tracks.map(async (audio) => {
            const response = await fetch(audio.currentSrc || audio.src);
            return audioContext.decodeAudioData(await response.arrayBuffer());
          })).catch((reason) => { exactLoading = null; throw reason; });
          const decoded = await exactLoading;
          if (setupId !== playbackSetupId) return false;
          if (!transport.exact) await transport.setExact(new BufferEngine(audioContext, decoded, gainNodes));
          for (const entry of along) await attachAlong(entry);
          await transport.setAlwaysStretch(true);
          speedWrap.dataset.engine = "stretch";
          return true;
        },
        imprecise: async () => {
          if (setupId !== playbackSetupId) return;
          exactLoading = null;
          await transport.setExact(null);  // frees the decoded copies
          if (!decodedTrial && !apple) await transport.setAlwaysStretch(false);  // these play decoded anyway
          speedWrap.dataset.engine = transport.stretching ? "stretch" : "stream";
        },
        songTimeAt: (time) => transport.songTimeAt(time),
        // A take's runs as one sound on the song's time at 100 % from 0:00, at the AudioContext's rate.
        songTake: async (runs) => {
          // the decoded stems' length: the media elements may not know theirs yet
          const rate = audioContext.sampleRate, frames = (await exactLoading)[0].length;
          const samples = await songTake(runs, rate, frames, startOffset, stretchOffline);
          return samples.subarray(Math.min(frames, Math.round(startOffset * rate)));
        },
        // A stem as one mono sound on the song's time from 0:00 (the decoded copy of precise()).
        stemSamples: async (index) => {
          const buffer = (await exactLoading)[index], rate = buffer.sampleRate, from = Math.round(startOffset * rate);
          const out = new Float32Array(Math.max(0, buffer.length - from));
          for (let c = 0; c < buffer.numberOfChannels; c++) {
            const channel = buffer.getChannelData(c);
            for (let i = 0; i < out.length; i++) out[i] += channel[from + i] / buffer.numberOfChannels;
          }
          return out;
        },
        // A sound on the song's time from 0:00 played by the decoded engines with the stems: {stop()}; null when the
        // project changed meanwhile.
        playAlong: async (samples, output) => {
          if (setupId !== playbackSetupId) return null;
          const rate = audioContext.sampleRate, frames = (await exactLoading)[0].length;
          const buffer = audioContext.createBuffer(1, frames, rate), at = Math.round(startOffset * rate);
          buffer.copyToChannel(samples.subarray(0, Math.max(0, frames - at)), 0, at);
          const entry = { buffer, output, handles: new Map() };
          along.add(entry);
          await attachAlong(entry);
          return {
            stop: () => {
              along.delete(entry);
              entry.handles.forEach((handle, engine) => engine.remove(handle));
              entry.handles.clear();
            },
          };
        },
        exportMix,
        current: () => setupId === playbackSetupId,
      });
    }
    if (original && finishedStates.has(project.job.status)) renderSeparateAgain(project);
    else if (original) renderJobProgress(selectedJobState || { job_status: project.job.status, progress: 0 });
  } catch (reason) {
    console.error("Playback setup failed", reason);
    heading.textContent = t("Could not prepare synchronized playback in this browser.");
    playbackPanel.replaceChildren(heading);
    playbackPanel.hidden = false;
  }
}

let openingProjectId = null;  // the last tab asked for: a slower answer for an earlier one is dropped
async function openProject(projectId) {
  if (projectId !== selectedProjectId) cleanupPlayback();
  openingProjectId = projectId;
  try {
    const project = await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}`);
    if (openingProjectId !== projectId) return;
    renderProject(project);
    renderProjects(await requestJson("/api/v1/projects"));
  } catch (error) {
    detailError.textContent = error.message;
    detailError.hidden = false;
  }
}

async function loadProjects(selectJobId = null, newJobIds = []) {
  try {
    const projects = await requestJson("/api/v1/projects");
    const set = chosenSet();
    const joining = set ? projects.filter((project) => newJobIds.includes(project.job_id)
      && !set.project_ids.includes(project.project_id)).map((project) => project.project_id) : [];
    if (joining.length) set.project_ids = [...set.project_ids, ...joining];
    renderProjects(projects);
    if (joining.length) putSetSongs(set);
    if (selectJobId) {
      const match = projects.find((project) => project.job_id === selectJobId);
      if (match) await openProject(match.project_id);
    } else if (!selectedProjectId && projects.length) {
      await openProject((shownProjects(projects)[0] || projects[0]).project_id);
    } else if (selectedProjectId) {
      const selected = projects.find((project) => project.project_id === selectedProjectId);
      if (!selected) {
        selectedProjectId = null;
        projectDetail.hidden = true;
        projectEmpty.hidden = false;
      }
    }
  } catch (error) {
    projectTabs.replaceChildren();
    const message = document.createElement("p");
    message.className = "tabs-empty";
    message.textContent = error.message;
    projectTabs.append(message);
  }
}

async function refreshBatch(batchId, selectedJobId) {
  try {
    const batch = await requestJson(`/api/v1/batches/${encodeURIComponent(batchId)}`);
    await loadProjects();
    if (!batchActiveStates.has(batch.status)) {
      const matching = [...projectTabs.querySelectorAll(".project-tab")].find((tab) => tab.dataset.jobId === selectedJobId);
      // Show the finished project only if the user has not moved on to another one meanwhile.
      if (matching && (!selectedProjectId || selectedProjectId === matching.dataset.projectId)) {
        await openProject(matching.dataset.projectId);
      }
      pollingTimer = null;
      return;
    }
    pollingTimer = window.setTimeout(() => refreshBatch(batchId, selectedJobId), 1200);
  } catch (_error) {
    pollingTimer = window.setTimeout(() => refreshBatch(batchId, selectedJobId), 2500);
  }
}

// Settings → Updates: the releases newer than this copy; the newest can be installed.
function renderReleases(result) {
  const releases = result.releases;
  if (releases.length === 0) {
    releaseList.replaceChildren();
    updatesMessage.textContent = t("Version {version} is installed. It is the latest.", { version: result.current });
    return;
  }
  updatesMessage.textContent = t("Version {version} is installed. A new one is available:", { version: result.current });
  releaseList.replaceChildren(...releases.map((release, index) => {
    const card = document.createElement("article");
    card.className = "release-card";
    const title = document.createElement("h3");
    title.textContent = release.name || release.tag_name;
    const published = document.createElement("p");
    published.textContent = new Date(release.published_at).toLocaleDateString(document.documentElement.lang, { dateStyle: "medium" });
    const notes = document.createElement("p");
    notes.className = "release-notes";
    notes.textContent = release.notes || t("This release has no description.");
    const link = document.createElement("a");
    link.href = release.url;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    link.textContent = t("Open on GitHub");
    card.append(title, published, notes, link);
    // A phone cannot replace itself: the browser downloads the release's APK and Android asks to install it.
    if (index === 0 && onPhone && release.apk) {
      const download = document.createElement("a");
      download.className = "primary-button";
      download.href = release.apk;
      download.dataset.action = "download-update";
      download.textContent = t("Download {tag}", { tag: release.tag_name });
      card.append(download);
    } else if (index === 0 && !onPhone) {
      const apply = document.createElement("button");
      apply.type = "button";
      apply.className = "primary-button";
      apply.dataset.action = "install-update";
      apply.textContent = t("Update to {tag}", { tag: release.tag_name });
      apply.addEventListener("click", async () => {
        if (!(await askConfirm({ title: t("Install “{name}”?", { name: release.name || release.tag_name }), text: t("The app will restart by itself. A running download or separation continues after the restart (a separation starts over). Your songs and settings are not affected."), action: t("Install"), danger: false }))) return;
        // The button itself shows each step: a message above the card went unnoticed (a user's report).
        apply.disabled = true;
        apply.setAttribute("aria-busy", "true");
        apply.textContent = t("Downloading…");
        updatesMessage.textContent = t("Downloading the update…");
        try {
          const before = (await requestJson("/api/v1/health")).process;
          await requestJson("/api/v1/updates/apply", {
            method: "POST",
            body: JSON.stringify({ tag_name: release.tag_name, confirmed: true }),
          });
          apply.textContent = t("Restarting…");
          updatesMessage.textContent = t("The app is restarting with the new version. If it needs new libraries, this takes a few minutes: the progress shows in the Einspila window.");
          await waitForRestart(before);
          window.location.reload();
        } catch (error) {
          updatesMessage.textContent = error.message;
          apply.textContent = t("Update to {tag}", { tag: release.tag_name });
          apply.disabled = false;
          apply.removeAttribute("aria-busy");
        }
      });
      card.append(apply);
    }
    return card;
  }));
}

// After an update the server answers again under a new process number: the new version is running.
async function waitForRestart(before) {
  for (;;) {
    await new Promise((resolve) => window.setTimeout(resolve, 1000));
    try {
      const response = await fetch("/api/v1/health", { cache: "no-store" });
      if (response.ok && (await response.json()).process !== before) return;
    } catch (_error) {
      // still restarting
    }
  }
}

async function checkUpdates() {
  checkUpdatesButton.disabled = true;
  updatesMessage.textContent = t("Checking GitHub for new versions…");
  try {
    renderReleases(await requestJson("/api/v1/updates"));
  } catch (error) {
    updatesMessage.textContent = error.message;
  } finally {
    checkUpdatesButton.disabled = false;
  }
}

// The separation model is chosen in Settings and remembered in this browser.
async function loadModels() {
  let saved = "";
  try { saved = localStorage.getItem("audio-stems-model") || ""; } catch (_error) { /* storage blocked: use the default */ }
  try {
    const models = await requestJson("/api/v1/models");
    selectedModel = (models.find((model) => model.name === saved) || models.find((model) => model.default) || models[0] || {}).name || "";
    modelOptions.replaceChildren(...models.map((model) => {
      const option = document.createElement("label");
      option.className = "model-option";
      const radio = document.createElement("input");
      radio.type = "radio";
      radio.name = "model";
      radio.value = model.name;
      radio.checked = model.name === selectedModel;
      radio.addEventListener("change", () => {
        selectedModel = model.name;
        storeSetting("audio-stems-model", model.name);
      });
      const name = document.createElement("span");
      name.className = "model-option-name";
      name.textContent = `${tServer(model.label || model.name)} · ${tn(model.stems.length, "{count} stem", "{count} stems")}`;
      const note = document.createElement("span");
      note.className = "model-option-note";
      note.textContent = tServer(model.description || "");
      if (model.seconds_per_audio_second) {
        const time = document.createElement("span");
        time.className = "model-option-time";
        time.textContent = `${t("{time} per minute of song", { time: perMinuteOfSong(model.seconds_per_audio_second) })} · ${model.measured
          ? t("from the latest separations on this computer") : t("an estimate, refined after the first separation")}`;
        note.append(document.createElement("br"), time);
      }
      option.append(radio, name, note);
      return option;
    }));
  } catch (error) {
    modelOptions.textContent = t("Could not load the models: {error}", { error: error.message });
  }
}

async function submitSearch(event) {
  event.preventDefault();
  if (pollingTimer !== null) window.clearTimeout(pollingTimer);
  const inputs = inputField.value.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
  if (inputs.length === 0) {
    setFormMessage(t("Enter a song title or a link."), true);
    return;
  }
  submitButton.disabled = true;
  setFormMessage(t("Adding to the queue…"));
  try {
    const created = await requestJson("/api/v1/batches", {
      method: "POST",
      body: JSON.stringify(selectedModel ? { inputs, model_name: selectedModel } : { inputs }),
    });
    inputField.value = "";
    inputField.style.height = "";
    closeSearch({ restoreFocus: false });
    await loadProjects(created.job_ids[0], created.job_ids);
    pollingTimer = window.setTimeout(() => refreshBatch(created.batch_id, created.job_ids[0]), 1200);
  } catch (error) {
    // The API names the problem with a link in English; the only place the dialog mentions YouTube.
    setFormMessage(/URL/.test(error.message) ? t("This link does not fit: YouTube links are supported (youtube.com, youtu.be).") : error.message, true);
  } finally {
    submitButton.disabled = false;
  }
}

async function uploadFiles(files) {
  if (files.length === 0) return;
  openSearch();
  if (pollingTimer !== null) window.clearTimeout(pollingTimer);
  submitButton.disabled = openFileButton.disabled = true;
  let created = null;
  try {
    for (const file of files) {
      setFormMessage(t("Uploading “{name}”…", { name: file.name }));
      const query = selectedModel ? `?model_name=${encodeURIComponent(selectedModel)}` : "";
      // The body is the file itself (no form encoding); the server reads its name from X-Filename.
      const response = await fetch(`/api/v1/uploads${query}`, {
        method: "POST", headers: { "X-Filename": encodeURIComponent(file.name) }, body: file,
      });
      const body = await response.json().catch(() => ({}));
      if (!response.ok) throw new Error(`${t("“{title}”", { title: file.name })}: ${tServer(body.error?.message) || t("could not upload")}`);
      created = body;
    }
    setFormMessage("");
    closeSearch({ restoreFocus: false });
  } catch (error) {
    setFormMessage(error.message, true);
  } finally {
    submitButton.disabled = openFileButton.disabled = false;
    fileInput.value = "";
  }
  if (created) {
    await loadProjects(created.job_ids[0], created.job_ids);
    pollingTimer = window.setTimeout(() => refreshBatch(created.batch_id, created.job_ids[0]), 1200);
  }
}

function formatBytes(bytes) {
  if (bytes >= 2 ** 30) return t("{n} GB", { n: formatDecimal(bytes / 2 ** 30) });
  return t("{n} MB", { n: Math.max(bytes ? 1 : 0, Math.round(bytes / 2 ** 20)) });
}

// The app's own confirmation (not window.confirm): resolves true when the action's button is pressed, false on
// «Cancel» or Esc. With run, the dialog stays open while it works and shows its error.
let confirmPending = null;
function askConfirm({ title, text, action, cancel = t("Cancel"), danger = true, run = null, option = null }) {
  confirmPending?.resolve(false);
  document.querySelector("#confirm-title").textContent = title;
  document.querySelector("#confirm-description").textContent = text;
  // option: a checkbox under the text, checked at first; run reads it (#confirm-option input)
  const optionLabel = document.querySelector("#confirm-option");
  optionLabel.hidden = !option;
  optionLabel.lastElementChild.textContent = option || "";
  optionLabel.firstElementChild.checked = true;
  document.querySelector("#confirm-cancel").textContent = cancel;
  confirmButton.textContent = action;
  confirmButton.className = danger ? "danger-action" : "primary-button";
  confirmError.hidden = true;
  if (!confirmDialog.open) confirmDialog.showModal();
  return new Promise((resolve) => { confirmPending = { resolve, run }; });
}

confirmButton.addEventListener("click", async () => {
  if (!confirmPending) return;
  const pending = confirmPending;
  if (pending.run) {
    confirmButton.disabled = true;
    confirmError.hidden = true;
    try {
      await pending.run();
    } catch (error) {
      confirmError.textContent = error.message;
      confirmError.hidden = false;
      return;
    } finally {
      confirmButton.disabled = false;
    }
  }
  confirmPending = null;
  confirmDialog.close("confirmed");
  pending.resolve(true);
});
confirmDialog.addEventListener("close", () => {
  confirmPending?.resolve(false);
  confirmPending = null;
});

async function deleteProject(projectId) {
  // Stop the stems first: Windows cannot delete a file the browser is still reading.
  if (projectId === selectedProjectId) cleanupPlayback();
  try {
    await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}`, { method: "DELETE" });
  } catch (error) {
    if (projectId === selectedProjectId) openProject(projectId);  // the project stays: bring its player back
    throw error;
  }
  if (projectId === selectedProjectId) {
    selectedProjectId = null;
    selectedProjectTitle = "";
  }
  await loadProjects();
}

// Appearance: theme and accent hue live on <html>; index.html re-applies the saved values on load.
function storeSetting(key, value) {
  try { localStorage.setItem(key, value); } catch (_error) { /* private mode: setting lasts this page only */ }
}

function applyTheme(theme) {
  if (theme === "light") document.documentElement.dataset.theme = "light";
  else delete document.documentElement.dataset.theme;
  themeButtons.forEach((button) => button.setAttribute("aria-pressed", String(button.dataset.themeChoice === theme)));
  themeColorMeta.content = getComputedStyle(document.documentElement).getPropertyValue("--bg").trim();
  if (window.AudioStemsTheme) window.AudioStemsTheme.color(themeColorMeta.content);  // Android: behind the system bars
}

themeButtons.forEach((button) => button.addEventListener("click", () => {
  applyTheme(button.dataset.themeChoice);
  storeSetting("audio-stems-theme", button.dataset.themeChoice);
}));
accentHueField.addEventListener("input", () => {
  document.documentElement.style.setProperty("--accent-h", accentHueField.value);
  storeSetting("audio-stems-accent-hue", accentHueField.value);
});
accentHueField.value = getComputedStyle(document.documentElement).getPropertyValue("--accent-h").trim() || "197";
applyTheme(document.documentElement.dataset.theme === "light" ? "light" : "dark");

searchTrigger.addEventListener("click", openSearch);
document.querySelector("#close-search").addEventListener("click", () => closeSearch());
searchOverlay.addEventListener("click", (event) => {
  if (event.target === searchOverlay) closeSearch();
});
document.querySelector("#close-settings").addEventListener("click", closeSettings);
document.querySelector("#help-trigger").addEventListener("click", openHelp);
queueTrigger.addEventListener("click", () => (queuePopover.hidden ? openQueue() : closeQueue()));
tabsTrigger.addEventListener("click", () => (tabsPopover.hidden ? openTabList() : closeTabList()));
setsTrigger.addEventListener("click", () => (setsPopover.hidden ? openSets() : closeSets()));
document.addEventListener("click", (event) => {
  // composedPath: a click that replaced its own button (a name field, a redrawn mark) is still inside
  const inside = (element) => event.composedPath().includes(element);
  if (!setsPopover.hidden && !inside(setsPopover) && !inside(setsTrigger) && !inside(confirmDialog)) closeSets();
  if (!queuePopover.hidden && !queuePopover.contains(event.target) && !queueTrigger.contains(event.target)) closeQueue();
  if (!tabsPopover.hidden && !inside(tabsPopover) && !inside(tabsTrigger) && !inside(confirmDialog)) closeTabList();
});
document.querySelector("#close-help").addEventListener("click", closeHelp);
helpOverlay.addEventListener("click", (event) => {
  if (event.target === helpOverlay) closeHelp();
});
settingsOverlay.addEventListener("click", (event) => {
  if (event.target === settingsOverlay) closeSettings();
});
const windowOpen = () => !searchOverlay.hidden || !settingsOverlay.hidden || !helpOverlay.hidden || !storeOverlay.hidden
  || Boolean(document.querySelector("dialog[open]"));

function isTextEntry(target) {
  if (!(target instanceof Element)) return false;
  if (target.isContentEditable || target.matches("textarea, select")) return true;
  return target.matches("input") && !["range", "checkbox", "radio", "button", "submit"].includes(target.type);
}

// Hotkeys work whenever a project is open and no text field has focus; event.code keeps
// S/M working on any keyboard layout.
document.addEventListener("keydown", (event) => {
  if ((event.ctrlKey || event.metaKey) && event.code === "KeyF") {
    event.preventDefault();
    openSearch();
    return;
  }
  if (event.key === "Escape" && document.querySelector("dialog[open]")) return;  // it closes that window only
  if (event.key === "Escape" && !searchOverlay.hidden) {
    closeSearch();
    return;
  }
  if (event.key === "Escape" && !storeOverlay.hidden) {
    closeStore();
    return;
  }
  if (event.key === "Escape" && !pluginAlertPopover.hidden) {
    pluginAlertPopover.hidden = true;
    return;
  }
  if (event.key === "Escape" && !languageMenu.hidden) {
    closeLanguageMenu();
    return;
  }
  if (event.key === "Escape" && !settingsOverlay.hidden) {
    closeSettings();
    return;
  }
  if (event.key === "Escape" && !queuePopover.hidden) {
    closeQueue();
    return;
  }
  if (event.key === "Escape" && !tabsPopover.hidden && !confirmDialog.open) {
    closeTabList();
    return;
  }
  if (event.key === "Escape" && !setsPopover.hidden && !confirmDialog.open) {
    closeSets();
    return;
  }
  if (event.key === "Escape" && !helpOverlay.hidden) {
    closeHelp();
    return;
  }
  // Tab never walks the focus (and its focus rings) outside dialogs; in a project it picks the next track.
  if (event.key === "Tab" && !windowOpen() && !isTextEntry(event.target)) {
    event.preventDefault();
    if (activeControls && !event.ctrlKey && !event.metaKey && !event.altKey) {
      activeControls.cycleSelection(event.shiftKey ? -1 : 1);
    }
    return;
  }
  // Tabs, also while a project has no player yet: 1-9 open the first nine, Q and W the previous and next (by key
  // position, so any layout works), round the ends.
  if (!windowOpen() && !event.ctrlKey && !event.metaKey && !event.altKey && !isTextEntry(event.target)) {
    const tabs = [...projectTabs.querySelectorAll(".project-tab")];
    const digit = /^(?:Digit|Numpad)([1-9])$/.exec(event.code);
    let target = null;
    if (digit) {
      target = tabs[Number(digit[1]) - 1];
    } else if ((event.code === "KeyQ" || event.code === "KeyW") && tabs.length) {
      const step = event.code === "KeyW" ? 1 : -1;
      // From the tab last asked for: the project may still be loading (and a poll redraws the tabs meanwhile).
      const current = tabs.findIndex((tab) => tab.dataset.projectId === (openingProjectId ?? selectedProjectId));
      target = tabs[current < 0 ? (step > 0 ? 0 : tabs.length - 1) : (current + step + tabs.length) % tabs.length];
    }
    if (digit || target) {
      event.preventDefault();
      if (target && target.dataset.projectId !== (openingProjectId ?? selectedProjectId)) {
        target.scrollIntoView({ block: "nearest", inline: "nearest" });
        openProject(target.dataset.projectId);
      }
      return;
    }
  }
  if (!activeControls || windowOpen()) return;
  if (event.ctrlKey || event.metaKey || event.altKey || isTextEntry(event.target)) return;
  const controls = activeControls;
  const actions = {
    ArrowLeft: () => controls.seekBy(-5),
    ArrowRight: () => controls.seekBy(5),
    Home: () => controls.seekTo(0),
    Escape: () => controls.dropLoop(),  // with no window open (those close first, above)
    Backspace: () => controls.toStartAndPause(),  // the ⏮ button: back to the start, paused
    ArrowUp: () => controls.nudgeMaster(5),
    ArrowDown: () => controls.nudgeMaster(-5),
    Space: () => controls.togglePlayback(),
    Enter: () => controls.togglePlayback(),
    NumpadEnter: () => controls.togglePlayback(),
    KeyS: () => controls.press("solo"),
    KeyM: () => controls.press("mute"),
    KeyV: () => controls.selectStemByName("vocals"),
    KeyD: () => controls.selectStemByName("drums"),
    KeyB: () => controls.selectStemByName("bass"),
    KeyG: () => controls.selectStemByName("guitar"),
    KeyP: () => controls.selectStemByName("piano"),
    KeyO: () => controls.selectStemByName("other"),
    // The «+» and «−» keys, by position, so any layout works: =/+ and -/_ on the main keys, and the numpad.
    Equal: () => controls.nudgeGain(10),
    NumpadAdd: () => controls.nudgeGain(10),
    Minus: () => controls.nudgeGain(-10),
    NumpadSubtract: () => controls.nudgeGain(-10),
  };
  const action = actions[event.code];
  if (action) {
    // preventDefault stops a focused button or slider from also reacting to the key.
    event.preventDefault();
    const toggles = ["Space", "Enter", "NumpadEnter", "KeyS", "KeyM"].includes(event.code);
    if (!(toggles && event.repeat)) action();
  } else if (event.target instanceof Element && event.target.matches('[data-control="gain"]')) {
    event.preventDefault(); // PageUp/PageDown must not change volume either
  }
});
document.querySelectorAll("[data-screen]").forEach((link) => {
  link.addEventListener("click", (event) => {
    event.preventDefault();
    activateScreen(link.dataset.screen);
  });
});
form.addEventListener("submit", submitSearch);
inputField.addEventListener("keydown", (event) => {
  // Enter starts the search, Shift+Enter adds a line; Enter that confirms an IME composition is left alone.
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    form.requestSubmit();
  }
});
openFileButton.addEventListener("click", () => fileInput.click());
fileInput.addEventListener("change", () => uploadFiles(Array.from(fileInput.files)));
let dragDepth = 0;  // dragenter/dragleave fire for every child element crossed
const draggingFiles = (event) => Array.from(event.dataTransfer?.types || []).includes("Files");
window.addEventListener("dragenter", (event) => {
  if (!draggingFiles(event)) return;
  event.preventDefault();
  dragDepth += 1;
  dropOverlay.hidden = false;
});
window.addEventListener("dragover", (event) => {
  if (draggingFiles(event)) event.preventDefault();  // allows the drop
});
window.addEventListener("dragleave", (event) => {
  if (!draggingFiles(event)) return;
  dragDepth = Math.max(0, dragDepth - 1);
  if (dragDepth === 0) dropOverlay.hidden = true;
});
window.addEventListener("drop", (event) => {
  if (!draggingFiles(event)) return;
  event.preventDefault();  // otherwise the browser opens the file itself
  dragDepth = 0;
  dropOverlay.hidden = true;
  uploadFiles(Array.from(event.dataTransfer.files));
});
inputField.addEventListener("input", () => {
  inputField.style.height = "auto";
  inputField.style.height = `${Math.min(inputField.scrollHeight, window.innerHeight * 0.4)}px`;
});

deleteProjectButton.addEventListener("click", () => {
  const projectId = deleteProjectButton.dataset.projectId;
  if (projectId) askDeleteProject(projectId, selectedProjectTitle, selectedProjectBytes);
});
document.querySelector("#confirm-cancel").addEventListener("click", () => confirmDialog.close("cancel"));
checkUpdatesButton.addEventListener("click", checkUpdates);
cleanStorageButton.addEventListener("click", cleanStorage);
deleteAllButton.addEventListener("click", deleteAllProjects);

// Plugins (version 22): page modules from the app's own store (web/plugins/<id>/plugin.mjs). A plugin exports
// project(ctx), called for every finished project opened; it may return a function that undoes what it added.
// ctx gives the extension points (docs/PLUGINS.md); parts that change sound or playback or run an analysis only
// for the permissions its manifest names. A plugin that throws is turned off, its error shown under ⚠.
const PERMISSION_LABELS = {
  sound: N_("Changes the sound while playing"),
  playback: N_("Changes what is played"),
  analysis: N_("Runs an analysis on this computer"),
  tone: N_("Plays its own sound"),
  input: N_("Records from your audio input"),
};
const storeOverlay = document.querySelector("#store-overlay");
const storeList = document.querySelector("#store-list");
const pluginAlert = document.querySelector("#plugin-alert");
const pluginAlertPopover = document.querySelector("#plugin-alert-popover");
let pluginList = [];  // the store: every plugin with installed, enabled and error
const loadedPlugins = new Map();  // id → its module, for the enabled ones
let pluginHost = null;  // the open project's extension points
const runningPlugins = new Map();  // id → undo everything it added to the open project
const settingsListeners = new Map();  // id → the open project's callbacks for a change of the plugin's settings
const settingsSaves = new Map();  // id → the timer of its next settings save
const listenersOf = (id) => settingsListeners.get(id) || settingsListeners.set(id, new Set()).get(id);

async function loadPlugins() {
  try {
    pluginList = await requestJson("/api/v1/plugins");
  } catch (_error) {
    pluginList = [];  // an older server or a broken answer: the app works without plugins
  }
  // Version 31: the beat grid, the tuner and the wheel zoom are part of the app, always on and not in the store; a beat
  // grid its user had turned off in the store stays hidden («Show the beat grid» in Settings).
  for (const plugin of pluginList.filter((item) => item.builtin)) {
    const turnedOff = plugin.installed && !plugin.enabled && !plugin.error;
    plugin.settings = { ...(turnedOff ? { show: false } : {}), ...(plugin.settings || {}) };
    Object.assign(plugin, { installed: true, enabled: true, error: null });
  }
  for (const plugin of pluginList.filter((item) => item.enabled && !loadedPlugins.has(item.id))) {
    try {
      loadedPlugins.set(plugin.id, await import(`./plugins/${plugin.id}/plugin.mjs`));
      startPlugin(plugin.id);
    } catch (error) {
      await pluginFailed(plugin.id, error);
    }
  }
  renderPluginViews();
}

function renderPluginViews() {
  renderStore();
  renderPluginAlert();
  const withSettings = renderInstalledPlugins();
  const store = pluginList.filter((plugin) => !plugin.builtin);
  const installed = store.filter((plugin) => plugin.installed).length;
  const summary = document.querySelector("#plugins-summary");
  summary.hidden = withSettings > 0;  // the plugins' settings say it then
  summary.textContent = store.length
    ? t("{installed} of {count} installed", { installed, count: store.length })
    : t("No plugins are available.");
}

// Calls of a plugin's code: an error (also a rejected promise) turns the plugin off instead of breaking the player.
function guarded(id, callback) {
  return (...args) => {
    try {
      const result = callback(...args);
      if (result && typeof result.catch === "function") result.catch((error) => pluginFailed(id, error));
      return result;
    } catch (error) {
      pluginFailed(id, error);
      return undefined;
    }
  };
}

function pluginContext(id, permissions, host) {
  const undo = [];
  const restored = new Set();  // what the plugin changed in the player, put back once when it stops
  const restoreOnStop = (key, step) => {
    if (restored.has(key)) return;
    restored.add(key);
    undo.push(step);
  };
  const listen = (listeners, callback) => {
    const wrapped = guarded(id, callback);
    listeners.add(wrapped);
    undo.push(() => listeners.delete(wrapped));
  };
  const data = `/api/v1/projects/${encodeURIComponent(host.projectId)}/plugins/${encodeURIComponent(id)}`;
  const ctx = {
    id, projectId: host.projectId, stems: host.stems, overlay: host.overlay, timeline: host.timeline, waves: host.waves,
    t, tn, formatDecimal,
    get duration() { return host.duration(); },
    get position() { return host.position(); },
    get playing() { return host.playing(); },
    get view() { return host.view(); },
    get bounds() {  // what a view may show: the play range, else the whole song
      const range = host.range();
      return range ? { start: range.start, end: Math.min(range.end, host.duration()) } : { start: 0, end: host.duration() };
    },
    get current() { return host.current(); },
    seek: (seconds) => host.seek(seconds),
    setView: (view) => {
      restoreOnStop("view", () => host.setView(null));
      host.setView(view);
    },
    onView: (callback) => listen(host.viewListeners, callback),
    // Where a followed playhead stays in the view (0-1; Zoom's own default when null): Practice keeps it at 60 %.
    get followLead() { return host.followLead ?? null; },
    setFollowLead: (lead) => {
      restoreOnStop("followLead", () => { host.followLead = null; });
      host.followLead = lead;
    },
    onTime: (callback) => listen(host.timeListeners, callback),
    on: (target, type, callback, options) => {
      const wrapped = guarded(id, callback);
      target.addEventListener(type, wrapped, options);
      undo.push(() => target.removeEventListener(type, wrapped, options));
    },
    add: (parent, element) => {  // an element of the plugin; it goes when the plugin stops
      parent.append(element);
      undo.push(() => element.remove());
      return element;
    },
    addFooter: (element) => ctx.add(host.footer, element),
    addHeader: (element) => {  // into the header, before the shortcuts' "?" (the tuner)
      document.querySelector("#help-trigger").before(element);
      undo.push(() => element.remove());
      return element;
    },
    setTitleNote: (note) => {  // a few characters after the project's name, on a phone in its tab (the chords' key); "" takes it away
      const set = (value) => document.querySelector("#screen-project").style.setProperty("--title-note", value ? JSON.stringify(value) : "none");
      restoreOnStop("titleNote", () => set(""));
      set(note);
    },
    addLane: (element) => ctx.add(host.lanes, element),  // a row over the stems, as wide as the waveforms
    addTrack: (options) => {  // a mixer row of its own under a stem (version 24): {index, row, left, wave, input, place, remove}
      const track = host.addTrack(options);
      undo.push(() => track.remove());
      return track;
    },
    get tracks() { return host.tracks(); },  // the plugins' tracks so far: [{index, name, label}]
    onTrack: (callback) => listen(host.trackListeners, callback),  // a plugin's track added later
    addStemControl: (index, element) => {
      host.stemControls[index].prepend(element);
      undo.push(() => element.remove());
      return element;
    },
    log: (event, details = {}, level = "info") => logEvent(`${id}_${event}`.toLowerCase().replace(/[^a-z0-9_]/g, "_").slice(0, 64), details, level, id),
    detailedWaveforms: () => host.detailedWaveforms(),
    levels: (index) => host.levels(index),
    get settings() { return (pluginList.find((item) => item.id === id) || {}).settings || {}; },
    onSettings: (callback) => listen(listenersOf(id), callback),
    saveSettings: (values) => {  // a setting changed in the project itself (the tuner's volume)
      const plugin = pluginList.find((item) => item.id === id);
      if (plugin) changePluginSettings(plugin, { ...values });
    },
    loadData: async () => (await requestJson(data)).data,
    saveData: (value) => requestJson(data, { method: "PUT", body: JSON.stringify({ data: value }) }),
  };
  if ((pluginList.find((item) => item.id === id) || {}).storage_mb) {  // its own files for this project (version 24)
    const file = (name) => `${data}/files/${encodeURIComponent(name)}`;
    ctx.files = {
      list: () => requestJson(`${data}/files`),  // {files: [{name, bytes}], limit_bytes}
      load: async (name) => {
        const response = await fetch(file(name));
        if (!response.ok) throw new Error(t("The request failed"));
        return response.arrayBuffer();
      },
      save: (name, body) => requestJson(file(name), { method: "PUT", body, headers: { "Content-Type": "application/octet-stream" } }),
      remove: (name) => requestJson(file(name), { method: "DELETE" }),
    };
  }
  if (permissions.includes("playback")) {
    Object.assign(ctx, {
      range: () => host.range(),
      setRange: (range) => {
        restoreOnStop("range", () => host.setRange(null));
        host.setRange(range);
      },
      dropLoop: () => host.dropLoop(),
    });
  }
  if (permissions.includes("sound")) {
    Object.assign(ctx, {
      audioContext: host.audioContext,
      setEffect: (index, chain) => {
        restoreOnStop(`effect ${index}`, () => host.setEffect(index, null));  // a removed plugin leaves the sound as it was
        host.setEffect(index, chain);
      },
    });
  }
  if (permissions.includes("tone")) ctx.audioContext = host.audioContext;  // its own sound, straight to the speakers
  if (permissions.includes("input")) {
    Object.assign(ctx, {
      audioContext: host.audioContext,
      precise: () => {
        restoreOnStop("precise", () => host.imprecise());
        return host.precise();
      },
      songTimeAt: (time) => host.songTimeAt(time),
      songTake: (runs) => host.songTake(runs),
      stemSamples: (index) => host.stemSamples(index),
      playAlong: (samples, output) => host.playAlong(samples, output),
      // the mix or the plugin's track alone as heard, saved as FLAC in Music/Exports/ (version 26): its file name
      exportMix: (options) => host.exportMix(options),
      // practice time (version 33): seconds added to today's for this song, with a judged take's numbers; all of it
      practice: {
        add: (entry) => (selectedProjectId === host.projectId
          ? requestJson("/api/v1/practice", { method: "POST", body: JSON.stringify({ project_id: host.projectId, title: selectedProjectTitle, ...entry }) })
          : Promise.resolve()),
        history: () => requestJson("/api/v1/practice"),
      },
    });
  }
  if (permissions.includes("analysis")) {
    Object.assign(ctx, {
      beats: () => host.beats(),
      analyze: (kind, onProgress = () => {}) => analyzeProject(host, kind, guarded(id, onProgress)),
      analysisState: (kind) => requestJson(`/api/v1/projects/${encodeURIComponent(host.projectId)}/${kind}`),
    });
  }
  return { ctx, undo: () => undo.splice(0).reverse().forEach((step) => step()) };
}

// A background analysis of the project (chords): asked for, then followed until it is done.
async function analyzeProject(host, kind, onProgress) {
  const url = `/api/v1/projects/${encodeURIComponent(host.projectId)}/${kind}`;
  let state = await requestJson(url, { method: "POST" });
  while (state.status === "queued" || state.status === "running") {
    onProgress(state.progress || 0);
    await new Promise((resolve) => window.setTimeout(resolve, 1000));
    if (!host.current()) return null;
    state = await requestJson(url);
  }
  if (state.status !== "done") throw new Error(tServer(state.error) || t("The analysis failed"));
  return state.result;
}

function startPlugins(host) {
  pluginHost = host;
  loadedPlugins.forEach((_module, id) => startPlugin(id));
}

function startPlugin(id) {
  const plugin = pluginList.find((item) => item.id === id);
  const module = loadedPlugins.get(id);
  if (!pluginHost || !plugin || !plugin.enabled || !module || runningPlugins.has(id)) return;
  const { ctx, undo } = pluginContext(id, plugin.permissions || [], pluginHost);
  const stop = () => undo();
  runningPlugins.set(id, stop);
  try {
    const result = module.project(ctx);
    Promise.resolve(result).then((cleanup) => {
      if (typeof cleanup === "function" && runningPlugins.get(id) === stop) {
        runningPlugins.set(id, () => {
          try { cleanup(); } finally { undo(); }
        });
      }
    }).catch((error) => pluginFailed(id, error));
  } catch (error) {
    pluginFailed(id, error);
  }
}

function stopPlugin(id) {
  const stop = runningPlugins.get(id);
  runningPlugins.delete(id);
  if (!stop) return;
  try {
    stop();
  } catch (error) {
    console.error(`Plugin ${id} could not stop`, error);
  }
}

function stopPlugins() {
  [...runningPlugins.keys()].forEach(stopPlugin);
  pluginHost = null;
}

async function pluginFailed(id, error) {
  const plugin = pluginList.find((item) => item.id === id);
  if (!plugin || !plugin.enabled) return;  // already turned off (one error may come from several calls)
  console.error(`Plugin ${id} failed`, error);
  logEvent("plugin_failed", { message: String((error && error.message) || error || ""), stack: String((error && error.stack) || "").slice(0, 2000) }, "error", id);
  const message = String((error && error.message) || error || "").slice(0, 500) || "Unknown error";
  plugin.enabled = false;
  plugin.error = message;
  stopPlugin(id);
  loadedPlugins.delete(id);
  renderPluginViews();
  try {
    Object.assign(plugin, await requestJson(`/api/v1/plugins/${encodeURIComponent(id)}/error`, {
      method: "POST", body: JSON.stringify({ message }),
    }));
  } catch (_error) { /* shown here anyway; the server learns it next time */ }
  renderPluginViews();
}

async function switchPlugin(plugin, enabled) {
  Object.assign(plugin, await requestJson(`/api/v1/plugins/${encodeURIComponent(plugin.id)}`, {
    method: "PUT", body: JSON.stringify({ enabled }),
  }));
  if (enabled) {
    try {
      loadedPlugins.set(plugin.id, await import(`./plugins/${plugin.id}/plugin.mjs`));
      startPlugin(plugin.id);
    } catch (error) {
      await pluginFailed(plugin.id, error);
    }
  } else {
    stopPlugin(plugin.id);
    loadedPlugins.delete(plugin.id);
  }
  renderPluginViews();
}

async function removePlugin(plugin) {
  const confirmed = await askConfirm({
    title: t("Remove “{name}”?", { name: t(plugin.name) }),
    text: t("What it keeps for your projects is deleted too. You can install it again from the store."),
    action: t("Remove"),
  });
  if (!confirmed) return;
  stopPlugin(plugin.id);
  loadedPlugins.delete(plugin.id);
  await requestJson(`/api/v1/plugins/${encodeURIComponent(plugin.id)}`, { method: "DELETE" });
  Object.assign(plugin, { installed: false, enabled: false, error: null });
  renderPluginViews();
}

// A plugin's settings changed in Settings → Plugins: the open project sees them at once, the server 400 ms later.
function changePluginSettings(plugin, values) {
  plugin.settings = values;
  listenersOf(plugin.id).forEach((callback) => callback(values));
  window.clearTimeout(settingsSaves.get(plugin.id));
  settingsSaves.set(plugin.id, window.setTimeout(() => {
    requestJson(`/api/v1/plugins/${encodeURIComponent(plugin.id)}/settings`, { method: "PUT", body: JSON.stringify({ settings: values }) })
      .catch((error) => console.error(`Plugin ${plugin.id}: settings not saved`, error));
  }, 400));
}

// Settings → Plugins (version 23): the plugins that are on and have settings (the module's settings(panel, api),
// drawn by the plugin); turning one on or off, installing and removing are the store's.
function renderInstalledPlugins() {
  const shown = pluginList.filter((plugin) => plugin.installed && plugin.enabled && typeof loadedPlugins.get(plugin.id)?.settings === "function");
  // the app's own (version 31) under Appearance, without a heading: their settings name themselves
  document.querySelector("#builtin-settings").replaceChildren(...shown.filter((plugin) => plugin.builtin).map((plugin) => {
    const panel = document.createElement("div");
    panel.className = "plugin-settings";
    panel.dataset.plugin = plugin.id;
    guarded(plugin.id, loadedPlugins.get(plugin.id).settings)(panel, {
      values: { ...(plugin.settings || {}) }, save: (values) => changePluginSettings(plugin, { ...values }), t, tn, formatDecimal,
    });
    return panel;
  }));
  document.querySelector("#installed-plugins").replaceChildren(...shown.filter((plugin) => !plugin.builtin).map((plugin) => {
    const item = document.createElement("div");
    item.className = "installed-plugin";
    item.dataset.plugin = plugin.id;
    const name = item.appendChild(document.createElement("h3"));
    name.textContent = t(plugin.name);
    const panel = item.appendChild(document.createElement("div"));
    panel.className = "plugin-settings";
    guarded(plugin.id, loadedPlugins.get(plugin.id).settings)(panel, {
      values: { ...(plugin.settings || {}) }, save: (values) => changePluginSettings(plugin, { ...values }), t, tn, formatDecimal,
    });
    return item;
  }));
  return shown.filter((plugin) => !plugin.builtin).length;
}

function renderStore() {
  storeList.replaceChildren(...pluginList.filter((plugin) => !plugin.builtin).map((plugin) => {
    const card = document.createElement("article");
    card.className = "store-card";
    card.dataset.plugin = plugin.id;
    const image = document.createElement("img");
    image.className = "store-image";
    image.src = `plugins/${encodeURIComponent(plugin.id)}/image.svg`;
    image.alt = "";
    const body = document.createElement("div");
    body.className = "store-body";
    const name = document.createElement("h2");
    name.textContent = t(plugin.name);
    const description = document.createElement("p");
    description.className = "store-description";
    description.textContent = t(plugin.description);
    const author = document.createElement("p");
    author.className = "store-author";
    author.textContent = t("By {author} · version {version}", { author: plugin.author, version: plugin.version });
    body.append(name, description, author);
    if ((plugin.permissions || []).length) {
      const permissions = document.createElement("ul");
      permissions.className = "store-permissions";
      plugin.permissions.forEach((permission) => {
        const item = document.createElement("li");
        item.textContent = t(PERMISSION_LABELS[permission] || permission);
        permissions.append(item);
      });
      body.append(permissions);
    }
    if (plugin.error) {
      const error = document.createElement("p");
      error.className = "store-error";
      error.textContent = t("Turned off because of an error: {error}", { error: plugin.error });
      body.append(error);
    }
    const actions = document.createElement("div");
    actions.className = "store-actions";
    const button = (text, className, action) => {
      const element = document.createElement("button");
      element.type = "button";
      element.className = className;
      element.textContent = text;
      element.dataset.action = action;
      element.addEventListener("click", async () => {
        element.disabled = true;
        try {
          if (action === "remove") await removePlugin(plugin);
          else await switchPlugin(plugin, action !== "disable");
        } catch (error) {
          element.disabled = false;
          author.textContent = error.message;
        }
      });
      actions.append(element);
    };
    const more = actions.appendChild(document.createElement("button"));
    more.type = "button";
    more.className = "quiet-button";
    more.textContent = t("Read more");
    more.dataset.action = "readme";
    more.addEventListener("click", () => showReadme(plugin));
    if (!plugin.installed) button(t("Install"), "primary-button", "install");
    else {
      if (plugin.enabled) button(t("Turn off"), "quiet-button", "disable");
      else button(t("Turn on"), "primary-button", "enable");
      button(t("Remove"), "quiet-button danger-quiet", "remove");
    }
    body.append(actions);
    card.append(image, body);
    return card;
  }));
}

// A plugin's README.md (in its folder, English) in a window over the store.
async function showReadme(plugin) {
  const { readmeHtml } = await import("./readme.mjs");
  const dialog = document.body.appendChild(document.createElement("dialog"));
  dialog.className = "confirm-dialog readme-dialog";
  dialog.setAttribute("aria-label", t(plugin.name));
  const close = dialog.appendChild(document.createElement("button"));
  close.type = "button";
  close.className = "icon-button readme-close";
  close.textContent = "✕";
  close.setAttribute("aria-label", t("Close"));
  close.addEventListener("click", () => dialog.close());
  const body = dialog.appendChild(document.createElement("div"));
  body.className = "readme-body";
  try {
    const response = await fetch(`plugins/${encodeURIComponent(plugin.id)}/README.md`);
    if (!response.ok) throw new Error(String(response.status));
    body.innerHTML = readmeHtml(await response.text());
  } catch {
    body.innerHTML = readmeHtml(`# ${t(plugin.name)}\n\n${t(plugin.description)}`);  // no README: the card's text
  }
  dialog.addEventListener("click", (event) => { if (event.target === dialog) dialog.close(); });  // a click outside
  dialog.addEventListener("close", () => dialog.remove());
  dialog.showModal();
}

function renderPluginAlert() {
  const broken = pluginList.filter((plugin) => plugin.installed && plugin.error && !plugin.builtin);
  pluginAlert.hidden = !broken.length;
  if (!broken.length) pluginAlertPopover.hidden = true;
  document.querySelector("#plugin-alert-list").replaceChildren(...broken.map((plugin) => {
    const item = document.createElement("div");
    item.className = "queue-item plugin-alert-item";
    const title = document.createElement("span");
    title.className = "queue-title";
    title.textContent = t("“{name}” is turned off", { name: t(plugin.name) });
    const meta = document.createElement("span");
    meta.className = "queue-meta";
    meta.textContent = plugin.error;
    const open = document.createElement("button");
    open.type = "button";
    open.className = "quiet-button";
    open.dataset.action = "open-plugin";
    open.textContent = t("Open");
    open.addEventListener("click", () => {
      pluginAlertPopover.hidden = true;
      openStore(plugin.id);
    });
    item.append(title, open, meta);
    return item;
  }));
}

function openStore(pluginId = null) {
  storeOverlay.hidden = false;
  renderStore();
  document.querySelector("#close-store").focus({ preventScroll: true });
  const card = pluginId && storeList.querySelector(`[data-plugin="${CSS.escape(pluginId)}"]`);
  if (card) {
    card.scrollIntoView({ block: "center" });
    card.dataset.highlight = "true";
    window.setTimeout(() => delete card.dataset.highlight, 2000);
  }
}

function closeStore() {
  storeOverlay.hidden = true;
}

document.querySelector("#open-store").addEventListener("click", () => openStore());
document.querySelector("#close-store").addEventListener("click", closeStore);
storeOverlay.addEventListener("click", (event) => {
  if (event.target === storeOverlay) closeStore();
});
pluginAlert.addEventListener("click", () => { pluginAlertPopover.hidden = !pluginAlertPopover.hidden; });
document.addEventListener("click", (event) => {
  if (!pluginAlertPopover.hidden && !pluginAlertPopover.contains(event.target) && !pluginAlert.contains(event.target)) pluginAlertPopover.hidden = true;
});

// Settings → Appearance → Language: the offered languages (the server lists those whose translation ships). A choice
// applies at once, in place: the project keeps playing; the cookie lets the server send the page in it next time.
const languageButton = document.querySelector("#language-button");
const languageMenu = document.querySelector("#language-menu");
const LANGUAGES = window.AUDIO_STEMS_LANGUAGES || [["en", "English", "English", false]];
const languageTag = (code) => ({ ua: "uk" })[code] || code;  // i18n.TAGS: <html lang> carries the BCP 47 tag

function renderLanguageMenu() {
  const current = document.documentElement.lang;
  const language = LANGUAGES.find(([code]) => languageTag(code) === current) || LANGUAGES[0];
  document.querySelector("#language-current").textContent = language[1];
  languageMenu.replaceChildren(...LANGUAGES.map(([code, own, english]) => {
    const item = document.createElement("button");
    item.type = "button";
    item.setAttribute("role", "option");
    item.setAttribute("aria-selected", String(languageTag(code) === current));
    item.dataset.language = code;
    item.translate = false;
    item.innerHTML = '<span class="language-own"></span><span class="language-english"></span>';
    item.firstChild.textContent = own;
    if (english !== own) item.lastChild.textContent = english;
    return item;
  }));
}

function closeLanguageMenu() {
  languageMenu.hidden = true;
  languageButton.setAttribute("aria-expanded", "false");
}

async function setLanguage(code) {
  const previous = window.AUDIO_STEMS_I18N || {};
  let dictionary = {};
  if (code !== "en") {
    const response = await fetch(`i18n/${code}.json`);
    if (!response.ok) throw new Error(t("The request failed"));
    dictionary = await response.json();
  }
  window.AUDIO_STEMS_I18N = dictionary;
  document.documentElement.lang = languageTag(code);
  document.documentElement.toggleAttribute("data-rtl", Boolean(LANGUAGES.find(([c]) => c === code)?.[3]));
  document.cookie = `audio-stems-language=${code}; path=/; max-age=315360000; SameSite=Lax`;
  translatePage(previous);
  renderLanguageMenu();
  document.querySelector("#hotkey-list").replaceChildren();  // built again in the new language when opened
  renderSets();
  loadProjects();
  loadModels();
  loadStorage();
  refreshQueue();
  renderPluginViews();
}

languageButton.addEventListener("click", () => {
  languageMenu.hidden = !languageMenu.hidden;
  languageButton.setAttribute("aria-expanded", String(!languageMenu.hidden));
  languageMenu.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: "nearest" });
});
languageMenu.addEventListener("click", (event) => {
  const item = event.target.closest("[data-language]");
  if (!item) return;
  closeLanguageMenu();
  setLanguage(item.dataset.language).catch((error) => { document.querySelector("#language-current").textContent = error.message; });
});
document.addEventListener("click", (event) => {
  if (!languageMenu.hidden && !languageMenu.contains(event.target) && !languageButton.contains(event.target)) closeLanguageMenu();
});
renderLanguageMenu();

// Reports to the author (PRIVACY.md): the dialog shows exactly what is sent; nothing goes without Send.
const sendReportButton = document.querySelector("#send-report");
const reportedProjects = new Set();

function reportText(report) {
  const system = { windows: "Windows", macos: "macOS", android: "Android", ios: "iOS" }[report.platform] || report.platform;
  const parts = [t("Only this is sent: version {version}, {system}.", { version: report.version, system })];
  if (report.stage) parts.push(t("Stage: {stage}.", { stage: report.stage }));
  if (report.message) parts.push(t("Error: {message}", { message: report.message }));
  parts.push(t("No name and no ID; the IP address is not kept."));
  return parts.join("\n");
}

sendReportButton.addEventListener("click", async () => {
  const projectId = selectedProjectId;
  let report;
  try {
    report = await requestJson(`/api/v1/projects/${encodeURIComponent(projectId)}/report`);
  } catch (error) {
    detailError.textContent = error.message;
    return;
  }
  const sent = await askConfirm({
    title: t("Send a report to the author?"), text: reportText(report), action: t("Send"), danger: false,
    run: () => requestJson("/api/v1/reports", { method: "POST", body: JSON.stringify({ kind: "error_report", project_id: projectId }) }),
  });
  if (sent) {
    reportedProjects.add(projectId);
    sendReportButton.hidden = true;
  }
});

async function askAboutInstall() {
  const question = await requestJson("/api/v1/reports/install").catch(() => null);
  if (!question?.ask || confirmDialog.open) return;
  const answer = (send) => requestJson("/api/v1/reports", { method: "POST", body: JSON.stringify({ kind: "install_ok", send }) });
  const sent = await askConfirm({
    title: t("Einspila is installed"), text: `${t("Tell the author it works?")}\n${reportText(question.report)}`,
    action: t("Send"), cancel: t("No, thanks"), danger: false, run: () => answer(true),
  });
  if (!sent) answer(false).catch(() => {});
}

loadPlugins();
loadSets().finally(() => loadProjects());
loadModels();
refreshQueue();
askAboutInstall();
// The phone apps built for the stores have no YouTube: only files can be opened there.
requestJson("/api/v1/health").then((health) => {
  if (health.version && !releaseList.children.length) {
    updatesMessage.textContent = t("Version {version} is installed. Updates are checked only when you ask.", { version: health.version });
  }
  if (health.search !== false) return;
  document.querySelectorAll("#submit-form, #search-overlay .or-divider").forEach((element) => { element.hidden = true; });
  const preview = document.querySelector("#search-preview");
  preview.textContent = t("Open audio file");
  preview.dataset.short = t("Open audio file");
}).catch(() => {});
if (location.hash === "#settings") openSettings();
