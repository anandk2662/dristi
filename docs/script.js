(() => {
  const html = document.documentElement;

  // 1. Theme toggle (persisted) + dark/light logo swap
  const themeToggle = document.getElementById("themeToggle");
  const logoEls = document.querySelectorAll("[data-logo-dark]");

  function applyTheme(theme) {
    html.setAttribute("data-theme", theme);
    localStorage.setItem("dristi-theme", theme);
    const metaTheme = document.querySelector('meta[name="theme-color"]');
    if (metaTheme) metaTheme.setAttribute("content", theme === "light" ? "#f7f7f8" : "#000000");
    logoEls.forEach((img) => {
      img.src = theme === "light" ? img.dataset.logoLight : img.dataset.logoDark;
    });
  }

  const savedTheme = localStorage.getItem("dristi-theme");
  if (savedTheme === "light" || savedTheme === "dark") {
    applyTheme(savedTheme);
  }

  themeToggle?.addEventListener("click", () => {
    const next = html.getAttribute("data-theme") === "dark" ? "light" : "dark";
    applyTheme(next);
  });

  // 2. Mobile nav menu
  const menuToggle = document.getElementById("menuToggle");
  const navLinks = document.getElementById("navLinks");
  menuToggle?.addEventListener("click", () => {
    const open = navLinks.classList.toggle("is-open");
    menuToggle.setAttribute("aria-expanded", String(open));
  });
  navLinks?.querySelectorAll("a").forEach((link) => {
    link.addEventListener("click", () => {
      navLinks.classList.remove("is-open");
      menuToggle?.setAttribute("aria-expanded", "false");
    });
  });

  // 3. Scroll progress bar
  const scrollProgress = document.getElementById("scrollProgress");
  function updateProgress() {
    const max = document.documentElement.scrollHeight - window.innerHeight;
    const pct = max > 0 ? Math.min(100, Math.max(0, (window.scrollY / max) * 100)) : 0;
    if (scrollProgress) scrollProgress.style.width = `${pct}%`;
  }
  window.addEventListener("scroll", updateProgress, { passive: true });
  updateProgress();

  // 4. Staggered scroll reveal
  const revealEls = document.querySelectorAll(".reveal");
  if ("IntersectionObserver" in window) {
    const io = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          const delay = Number(entry.target.getAttribute("data-delay") || 0);
          setTimeout(() => entry.target.classList.add("is-visible"), delay);
          io.unobserve(entry.target);
        });
      },
      { threshold: 0.1, rootMargin: "0px 0px -30px 0px" }
    );
    revealEls.forEach((el) => io.observe(el));
  } else {
    revealEls.forEach((el) => el.classList.add("is-visible"));
  }

  // 5. Pointer-follow spotlight on cards
  document.querySelectorAll(".spotlight").forEach((card) => {
    card.addEventListener("pointermove", (e) => {
      const rect = card.getBoundingClientRect();
      card.style.setProperty("--mx", `${e.clientX - rect.left}px`);
      card.style.setProperty("--my", `${e.clientY - rect.top}px`);
    });
  });

  // 6. Interactive Hero Voice Simulator — covers all 11 Indian languages + Case I/II dual-script toggle
  const demoTurns = [
    {
      lang: "hi-IN",
      state: "Speaking · hi-IN (auto)",
      userLabel: "Voice command · hi-IN",
      user: "कल सुबह सात बजे का अलार्म लगा दो",
      trace: "set_alarm({ hour: 7, minute: 0 }) → OK",
      native: "जी, मैंने कल सुबह 7:00 बजे का अलार्म लगा दिया है।",
      english: "Ji, maine kal subah 7:00 baje ka alarm laga diya hai.",
      extra: "Alarm set via Android Clock intent. Audio speaks Hindi while screen shows English transliteration.",
      caption: "bulbul:v4-flash · Speaking in Hindi",
      topChip: "saaras:v4 · Detected hi-IN",
      bottomChip: "Alarm scheduled · 07:00",
    },
    {
      lang: "ta-IN",
      state: "Speaking · ta-IN (auto)",
      userLabel: "Voice command · ta-IN",
      user: "இப்போது Do Not Disturb ஆன் செய்",
      trace: "set_dnd({ enabled: true }) → OK",
      native: "சரி, Do Not Disturb ஆன் செய்துவிட்டேன்.",
      english: "Sari, Do Not Disturb on seithuvitten.",
      extra: "DND policy access verified locally via PermissionChecker before executing.",
      caption: "bulbul:v4-flash · Speaking in Tamil",
      topChip: "saaras:v4 · Detected ta-IN",
      bottomChip: "DND enabled · Allowed",
    },
    {
      lang: "bn-IN",
      state: "Speaking · bn-IN (auto)",
      userLabel: "Voice command · bn-IN",
      user: "প্রতিদিন রাত দশটায় রিমাইন্ডার দাও",
      trace: "schedule_task(DAILY, 22:00) → Saved",
      native: "ঠিক আছে, প্রতিদিন রাত ১০টায় রিমাইন্ডার সেট করেছি।",
      english: "Thik ache, protidin raat 10tay reminder set korechi.",
      extra: "Recurring reminder stored in Room TaskDatabase and scheduled with WorkManager.",
      caption: "bulbul:v4-flash · Speaking in Bengali",
      topChip: "saaras:v4 · Detected bn-IN",
      bottomChip: "Daily task · WorkManager",
    },
    {
      lang: "te-IN",
      state: "Speaking · te-IN (auto)",
      userLabel: "Voice command · te-IN",
      user: "పది నిమిషాల టైమర్ పెట్టు",
      trace: "set_timer({ minutes: 10 }) → OK",
      native: "సరే, పది నిమిషాల టైమర్ ప్రారంభించాను.",
      english: "Sare, padi nimishala timer prarambhinchanu.",
      extra: "Started directly using Android's Clock timer intent with zero cloud relay.",
      caption: "bulbul:v4-flash · Speaking in Telugu",
      topChip: "saaras:v4 · Detected te-IN",
      bottomChip: "Timer started · 10:00",
    },
    {
      lang: "en-IN",
      state: "Speaking · en-IN (auto)",
      userLabel: "Voice command · en-IN",
      user: "Read my latest notification and mute media",
      trace: "list_notifications() · set_volume(media=0) → OK",
      native: "You have 1 message from Aarav. Media volume is now muted.",
      english: "You have 1 message from Aarav. Media volume is now muted.",
      extra: "Two chained Android actions completed inside one turn with full trace inspection.",
      caption: "bulbul:v4-flash · Speaking in English (IN)",
      topChip: "saaras:v4 · Detected en-IN",
      bottomChip: "2 tools run · Allowed",
    },
    {
      lang: "mr-IN",
      state: "Speaking · mr-IN (auto)",
      userLabel: "Voice command · mr-IN",
      user: "आवाज कमी करा आणि मीटिंगची आठवण द्या",
      trace: "set_volume(30%) · schedule_task(ONCE) → OK",
      native: "मी आवाज कमी केला आहे आणि मीटिंगचा रिमाइंडर लावला आहे.",
      english: "Mi awaj kami kela ahe ani meetingcha reminder lavla ahe.",
      extra: "Offline volume control + scheduled reminder persisted across device reboots.",
      caption: "bulbul:v4-flash · Speaking in Marathi",
      topChip: "saaras:v4 · Detected mr-IN",
      bottomChip: "Volume + reminder set",
    },
    {
      lang: "gu-IN",
      state: "Speaking · gu-IN (auto)",
      userLabel: "Voice command · gu-IN",
      user: "આજની મીટિંગની વિગત નોટિફિકેશનમાં બતાવો",
      trace: "send_notification('Meeting reminder') → OK",
      native: "મેં આજની મીટિંગ માટે નોટિફિકેશન મોકલી દીધું છે.",
      english: "Me aajni meeting mate notification mokli didhu che.",
      extra: "Local notification posted straight on-device after runtime permission check.",
      caption: "bulbul:v4-flash · Speaking in Gujarati",
      topChip: "saaras:v4 · Detected gu-IN",
      bottomChip: "Notification posted",
    },
    {
      lang: "kn-IN",
      state: "Speaking · kn-IN (auto)",
      userLabel: "Voice command · kn-IN",
      user: "ಅಪ್ಪನ ಫೋನ್ ನಂಬರ್ ಹುಡುಕು",
      trace: "search_contacts({ query: 'Appa' }) → OK",
      native: "ಅಪ್ಪನ ನಂಬರ್ ಸಿಕ್ಕಿದೆ, ಈಗ ಪರದೆಯ ಮೇಲೆ ತೋರಿಸುತ್ತಿದ್ದೇನೆ.",
      english: "Appana number sikkide, eega paradeya mele torisuttiddene.",
      extra: "Contacts lookup ran locally after READ_CONTACTS & Dristi tool toggle verification.",
      caption: "bulbul:v4-flash · Speaking in Kannada",
      topChip: "saaras:v4 · Detected kn-IN",
      bottomChip: "Contact found locally",
    },
    {
      lang: "ml-IN",
      state: "Speaking · ml-IN (auto)",
      userLabel: "Voice command · ml-IN",
      user: "വൈഫൈ സെറ്റിംഗ്സ് തുറക്കൂ",
      trace: "open_settings({ page: 'wifi' }) → OK",
      native: "തീർച്ചയായും, വൈഫൈ സെറ്റിംഗ്സ് തുറക്കുന്നു.",
      english: "Theerchayayum, Wi-Fi settings thurakkunnu.",
      extra: "Android system settings opened immediately using native SettingsTool intent.",
      caption: "bulbul:v4-flash · Speaking in Malayalam",
      topChip: "saaras:v4 · Detected ml-IN",
      bottomChip: "Settings opened",
    },
    {
      lang: "pa-IN",
      state: "Speaking · pa-IN (auto)",
      userLabel: "Voice command · pa-IN",
      user: "ਸਵੇਰੇ ਛੇ ਵਜੇ ਦਾ ਰੋਜ਼ਾਨਾ ਅਲਾਰਮ ਲਗਾਓ",
      trace: "set_alarm({ hour: 6, minute: 0 }) → OK",
      native: "ਠੀਕ ਹੈ, ਸਵੇਰੇ 6 ਵਜੇ ਦਾ ਅਲਾਰਮ ਲਗਾ ਦਿੱਤਾ ਹੈ।",
      english: "Theek hai, savere 6 vaje da alarm laga ditta hai.",
      extra: "Voice responds in Punjabi while on-screen text stays readable in English script.",
      caption: "bulbul:v4-flash · Speaking in Punjabi",
      topChip: "saaras:v4 · Detected pa-IN",
      bottomChip: "Alarm set · 06:00",
    },
    {
      lang: "od-IN",
      state: "Speaking · or/od-IN (auto)",
      userLabel: "Voice command · or-IN",
      user: "ମୋର ଶେଷ କଲ୍ ଲଗ୍ ଦେଖାଅ",
      trace: "read_call_log({ limit: 3 }) → OK",
      native: "ଆପଣଙ୍କର ଶେଷ ତିନୋଟି କଲ୍ ବିବରଣୀ ଏଠାରେ ଅଛି।",
      english: "Apanankara sesha tinoti call bibarani ethare achhi.",
      extra: "Automatic Odia code mapping: or-IN for Saaras STT ↔ od-IN for Bulbul TTS.",
      caption: "bulbul:v4-flash · Speaking in Odia",
      topChip: "saaras:v4 · Detected or-IN",
      bottomChip: "Call log fetched locally",
    },
  ];

  let turnIndex = 0;
  let englishMode = false;

  const demoChat = document.getElementById("demoChat");
  const demoState = document.getElementById("demoState");
  const demoUserLabel = document.getElementById("demoUserLabel");
  const demoUserText = document.getElementById("demoUserText");
  const demoTrace = document.querySelector("#demoTrace .trace-code");
  const demoVoiceTag = document.getElementById("demoVoiceTag");
  const demoAssistantText = document.getElementById("demoAssistantText");
  const demoExtraNote = document.getElementById("demoExtraNote");
  const demoCaption = document.getElementById("demoCaption");
  const demoFloatTop = document.getElementById("demoFloatTop");
  const demoFloatBottom = document.getElementById("demoFloatBottom");
  const demoModeToggle = document.getElementById("demoModeToggle");
  const demoNextTurn = document.getElementById("demoNextTurn");
  const langPills = document.querySelectorAll(".lang-pill");

  function renderDemoTurn(animate = true) {
    const turn = demoTurns[turnIndex];
    langPills.forEach((pill, i) => pill.classList.toggle("active", i === turnIndex));

    const update = () => {
      if (demoState) demoState.textContent = turn.state;
      if (demoUserLabel) demoUserLabel.textContent = turn.userLabel;
      if (demoUserText) demoUserText.textContent = turn.user;
      if (demoTrace) demoTrace.textContent = turn.trace;
      if (demoVoiceTag) demoVoiceTag.textContent = `TTS: ${turn.lang}`;
      if (demoAssistantText) demoAssistantText.textContent = englishMode ? turn.english : turn.native;
      if (demoExtraNote) {
        demoExtraNote.hidden = !englishMode;
        demoExtraNote.textContent = turn.extra;
      }
      if (demoCaption) demoCaption.textContent = turn.caption;
      if (demoFloatTop) demoFloatTop.textContent = turn.topChip;
      if (demoFloatBottom) demoFloatBottom.textContent = turn.bottomChip;
      if (demoModeToggle) {
        demoModeToggle.textContent = englishMode ? "EN text" : "Native";
        demoModeToggle.classList.toggle("is-english", englishMode);
      }
    };

    if (!animate || !demoChat) {
      update();
      return;
    }
    demoChat.classList.add("is-switching");
    setTimeout(() => {
      update();
      demoChat.classList.remove("is-switching");
    }, 170);
  }

  demoModeToggle?.addEventListener("click", () => {
    englishMode = !englishMode;
    renderDemoTurn(true);
  });

  demoNextTurn?.addEventListener("click", () => {
    turnIndex = (turnIndex + 1) % demoTurns.length;
    renderDemoTurn(true);
  });

  langPills.forEach((pill) => {
    pill.addEventListener("click", () => {
      turnIndex = Number(pill.dataset.demo || 0);
      renderDemoTurn(true);
      document.getElementById("top")?.scrollIntoView({ behavior: "smooth" });
    });
  });

  // 7. Interactive How It Works stepper
  const flowData = [
    {
      tag: "Step 01 · Input Layer",
      title: "Speak naturally — continuous or one-shot",
      desc: "Tap the mic for continuous live voice sessions captured via native AudioRecord (16 kHz mono PCM16, 20 ms chunks) with optional Acoustic Echo Cancellation, use one-shot dictation in the composer, or type in any script.",
      code: "AudioRecord (VOICE_RECOGNITION / AEC) → 640 B PCM16 chunks @ 20 ms",
    },
    {
      tag: "Step 02 · Speech Recognition",
      title: "Auto-detect & transcribe in all Indian languages",
      desc: "Audio streams over OkHttp WebSocket straight to Sarvam's Saaras v4 realtime endpoint with VAD endpointing enabled. Partial transcripts appear live, and final utterances commit directly into Room history.",
      code: "wss://api.sarvam.ai/speech-to-text-realtime/ws?model=saaras:v4&mode=transcribe&language_code=auto",
    },
    {
      tag: "Step 03 · Reasoning & Planning",
      title: "Full conversation context via Sarvam 105B",
      desc: "Chat completions run directly against Sarvam's v2 endpoint using your Keystore-encrypted API key. Reasoning blocks (<think>) are separated cleanly from spoken answers and displayed in an expandable trace.",
      code: "POST https://api.sarvam.ai/v2/chat/completions · sarvam-105b / sarvam-105b-conversations",
    },
    {
      tag: "Step 04 · Two-Layer Consent Gate",
      title: "Safe Android actions & offline routines",
      desc: "Before any device tool runs, ToolRegistry verifies both the Android OS runtime/special permission and Dristi's own tool toggle — backed by ConfirmationCoordinator for origin-aware safety.",
      code: "ToolRegistry.execute(name, args) → OS Check ∧ Tool Switch ∧ Confirmation",
    },
    {
      tag: "Step 05 · Voice Synthesis & Sync",
      title: "Speak back, schedule reminders & persist locally",
      desc: "Responses play through Bulbul v4 Flash or v3 WebSocket as raw PCM16 frames via AudioTrack, recurring tasks register in WorkManager, and Room persists history, traces, and cached voice previews.",
      code: "wss://api.sarvam.ai/text-to-speech/ws?model=bulbul:v4-flash → AudioTrack + WorkManager + Room",
    },
  ];

  const stepBtns = document.querySelectorAll(".flow-step");
  const flowPanel = document.getElementById("flowPanel");
  const flowTag = document.getElementById("flowTag");
  const flowTitle = document.getElementById("flowTitle");
  const flowDesc = document.getElementById("flowDesc");
  const flowCode = document.getElementById("flowCode");
  const flowDots = document.querySelectorAll("#flowDots span");

  let activeStep = 0;
  let flowTimer = null;

  function setStep(idx) {
    activeStep = idx;
    const item = flowData[idx];
    stepBtns.forEach((btn, i) => {
      const active = i === idx;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-selected", String(active));
    });
    flowDots.forEach((dot, i) => dot.classList.toggle("active", i === idx));
    if (flowPanel) flowPanel.classList.add("is-switching");
    setTimeout(() => {
      if (flowTag) flowTag.textContent = item.tag;
      if (flowTitle) flowTitle.textContent = item.title;
      if (flowDesc) flowDesc.textContent = item.desc;
      if (flowCode) flowCode.textContent = item.code;
      if (flowPanel) flowPanel.classList.remove("is-switching");
    }, 120);
  }

  function startFlowCycle() {
    stopFlowCycle();
    flowTimer = setInterval(() => setStep((activeStep + 1) % flowData.length), 5600);
  }

  function stopFlowCycle() {
    if (flowTimer) {
      clearInterval(flowTimer);
      flowTimer = null;
    }
  }

  stepBtns.forEach((btn) => {
    btn.addEventListener("click", () => {
      setStep(Number(btn.dataset.step));
      startFlowCycle();
    });
  });

  const flowLayout = document.querySelector(".flow-layout");
  flowLayout?.addEventListener("mouseenter", stopFlowCycle);
  flowLayout?.addEventListener("mouseleave", startFlowCycle);
  startFlowCycle();

  // 8. Screenshot Lightbox
  const shots = Array.from(document.querySelectorAll(".shot-card")).map((card) => {
    const img = card.querySelector("img");
    const title = card.querySelector("figcaption strong")?.textContent || "";
    const sub = card.querySelector("figcaption span")?.textContent || "";
    return { src: img.getAttribute("src"), alt: img.getAttribute("alt"), caption: `${title} — ${sub}` };
  });

  const lightbox = document.getElementById("lightbox");
  const lightboxImg = document.getElementById("lightboxImg");
  const lightboxCaption = document.getElementById("lightboxCaption");
  let lightboxIndex = 0;

  function openLightbox(index) {
    lightboxIndex = (index + shots.length) % shots.length;
    const item = shots[lightboxIndex];
    if (lightboxImg) {
      lightboxImg.src = item.src;
      lightboxImg.alt = item.alt;
    }
    if (lightboxCaption) lightboxCaption.textContent = item.caption;
    if (lightbox) lightbox.hidden = false;
    document.body.style.overflow = "hidden";
  }

  function closeLightbox() {
    if (lightbox) lightbox.hidden = true;
    document.body.style.overflow = "";
  }

  document.querySelectorAll(".shot-card").forEach((card) => {
    const idx = Number(card.dataset.index);
    card.addEventListener("click", () => openLightbox(idx));
    card.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        openLightbox(idx);
      }
    });
  });

  document.getElementById("lightboxClose")?.addEventListener("click", closeLightbox);
  document.getElementById("lightboxPrev")?.addEventListener("click", () => openLightbox(lightboxIndex - 1));
  document.getElementById("lightboxNext")?.addEventListener("click", () => openLightbox(lightboxIndex + 1));
  lightbox?.addEventListener("click", (e) => {
    if (e.target === lightbox) closeLightbox();
  });
  window.addEventListener("keydown", (e) => {
    if (lightbox?.hidden) return;
    if (e.key === "Escape") closeLightbox();
    if (e.key === "ArrowLeft") openLightbox(lightboxIndex - 1);
    if (e.key === "ArrowRight") openLightbox(lightboxIndex + 1);
  });
})();
