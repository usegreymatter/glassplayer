package com.glassplayer.tv.hub.data

/**
 * Arabic wording for the phone setup pages and the server's own replies, keyed by the English the
 * templates emit. Latin names are isolated at render time by [LanPageI18n.isolateLatin].
 * A template string with no entry here shows in English; LanPageI18nTest renders every page to catch that.
 */
internal object LanPageArabic {
    private const val SAVED = "تم الحفظ على GlassPlayer TV"

    val TEXT: Map<String, String> = mapOf(
        // Navigation and titles
        "Setup" to "الإعداد",
        "Send to TV" to "إرسال إلى التلفزيون",
        "Remote" to "الريموت",
        "Movie Night" to "ليلة الأفلام",
        "Order" to "الطلب",
        "Logs" to "السجلات",
        "GlassPlayer TV Setup" to "إعداد GlassPlayer TV",
        "Scan the QR code on your TV to open GlassPlayer Setup." to "امسح رمز QR على التلفزيون لفتح إعداد GlassPlayer.",

        // Setup form
        "Only your Real-Debrid key is needed to start watching. Everything else is optional and tucked below. Blank fields keep saved values." to
            "يكفي مفتاح Real-Debrid لبدء المشاهدة. كل ما عداه اختياري وموجود بالأسفل. الحقول الفارغة تُبقي القيم المحفوظة.",
        "Addon Link (optional)" to "رابط إضافة (اختياري)",
        "✓ Addon Link (optional)" to "✓ رابط إضافة (اختياري)",
        "1. Real-Debrid API Key (Direct Paste)" to "1. مفتاح Real-Debrid API (لصق مباشر)",
        "Paste key from real-debrid.com/apitoken" to "الصق المفتاح من real-debrid.com/apitoken",
        "Streams 4K HDR movies with zero buffering. All profiles on your home Wi-Fi can share one key. Just don't stream from two different Wi-Fi/VPN networks at the same time." to
            "تشغيل أفلام 4K HDR دون تقطيع. يمكن لكل الملفات الشخصية على شبكة Wi-Fi المنزلية استخدام مفتاح واحد، لكن لا تشغّل من شبكتَي Wi-Fi/VPN مختلفتين في الوقت نفسه.",
        "Use my own addon link instead" to "استخدام رابط الإضافة الخاص بي بدلًا من ذلك",
        "Addon Links (optional)" to "روابط الإضافات (اختياري)",
        "None" to "لا يوجد",
        "Add addon links" to "إضافة روابط إضافات",
        "Saved addon links are hidden because they can contain private tokens. Untick one to remove it, or paste a new URL to replace it. Paste 2–3 Stremio-compatible addon URLs (one per line) to add more. GlassPlayer queries all of them in parallel so if one is slow or uncached, another finds an instant 4K stream automatically." to
            "روابط الإضافات المحفوظة مخفية لأنها قد تحتوي على رموز خاصة. ألغِ تحديد رابط لحذفه، أو الصق رابطًا جديدًا لاستبداله. لإضافة المزيد الصق 2–3 روابط إضافات متوافقة مع Stremio (رابط في كل سطر). يستعلم GlassPlayer منها جميعًا معًا، فإن كان أحدها بطيئًا عثر غيره على بث 4K فوري.",
        "Replace this addon (paste a new URL)" to "استبدل هذه الإضافة (الصق رابطًا جديدًا)",
        "keep" to "إبقاء",
        "hidden" to "مخفي",
        "Save to TV" to "حفظ على التلفزيون",
        "Multi-Debrid Failover (TorBox, AllDebrid, Premiumize)" to "خدمات Debrid احتياطية (TorBox وAllDebrid وPremiumize)",
        "Add 1 or more Debrid keys — GlassPlayer automatically fails over to find instant 4K streams." to
            "أضف مفتاح Debrid أو أكثر، وينتقل GlassPlayer بينها تلقائيًا للعثور على بث 4K فوري.",
        "TorBox API Key (Optional — Multi-IP)" to "مفتاح TorBox API (اختياري، عدة عناوين IP)",
        "Optional — torbox.app/settings" to "اختياري: torbox.app/settings",
        "AllDebrid API Key (Optional — Backup Cache)" to "مفتاح AllDebrid API (اختياري، تخزين احتياطي)",
        "Optional — alldebrid.com/apikeys" to "اختياري: alldebrid.com/apikeys",
        "Premiumize API Key (Optional — Rare & Usenet Cache)" to "مفتاح Premiumize API (اختياري، للمحتوى النادر وUsenet)",
        "Optional — premiumize.me/account" to "اختياري: premiumize.me/account",
        "Optional Features (Posters+, Voice AI, Subtitles, Sync)" to "ميزات اختيارية (ملصقات، ذكاء صوتي، ترجمة، مزامنة)",
        "TMDB API Key or Read Token" to "مفتاح TMDB API أو رمز القراءة",
        "Optional — free at themoviedb.org" to "اختياري: مجاني من themoviedb.org",
        "Posters & search already work out of the box. Add this for Netflix/Apple TV+ rows, trailers & movie collections." to
            "الملصقات والبحث يعملان مباشرة. أضِفه للحصول على صفوف Netflix/Apple TV+ والإعلانات ومجموعات الأفلام.",
        "OpenAI API Key" to "مفتاح OpenAI API",
        "Optional — sk-..." to "اختياري: sk-...",
        "Unlocks Voice AI, mid-movie zero-spoiler Q&A, 1-click subtitle translation & AI chapters." to
            "يفعّل الذكاء الصوتي، والأسئلة أثناء الفيلم دون حرق الأحداث، وترجمة الترجمات بنقرة، وفصول AI.",
        "SubDL API Key" to "مفتاح SubDL API",
        "Optional — free at subdl.com" to "اختياري: مجاني من subdl.com",
        "Automatically downloads missing subtitles in your preferred language." to "ينزّل الترجمات الناقصة بلغتك المفضلة تلقائيًا.",
        "OpenSubtitles API Key" to "مفتاح OpenSubtitles API",
        "Optional fallback subtitle key" to "مفتاح ترجمة احتياطي (اختياري)",
        "Trakt Client ID" to "معرّف عميل Trakt",
        "Optional — syncs watch history across devices" to "اختياري: يزامن سجل المشاهدة بين الأجهزة",
        "Trakt Client Secret" to "سر عميل Trakt",
        "Trakt OAuth Client Secret" to "سر عميل Trakt OAuth",
        "Picture, Language & Family Safe Mode" to "الصورة واللغة ووضع العائلة الآمن",
        "Preferred Subtitle Language" to "لغة الترجمة المفضلة",
        "Off (no subtitles)" to "إيقاف (بدون ترجمة)",
        "Watch Region (2-letter code, e.g. US, GB, AE)" to "منطقة المشاهدة (رمز من حرفين، مثل US أو GB أو AE)",
        "TV supports Dolby Vision (leave off for Samsung / HDR10+ / SDR TVs)" to
            "التلفزيون يدعم Dolby Vision (اتركه معطّلًا في أجهزة Samsung / HDR10+ / SDR)",
        "Family Safe Mode Skip-List URL (.edl or .json)" to "رابط قائمة التخطي لوضع العائلة الآمن (.edl أو .json)",
        "https://example.com/movie.edl or .json" to "https://example.com/movie.edl أو .json",
        "Public https:// URL only. Used when Auto-Skip Marked Explicit Scenes is enabled on your TV." to
            "روابط https:// العامة فقط. يُستخدم عند تفعيل التخطي التلقائي للمشاهد الصريحة على التلفزيون.",
        "Backup Real-Debrid API Key" to "مفتاح Real-Debrid API احتياطي",
        "Optional failover key" to "مفتاح احتياطي (اختياري)",
        "Used automatically if your main key ever expires or hits a 2-network conflict." to
            "يُستخدم تلقائيًا إذا انتهت صلاحية المفتاح الأساسي أو حدث تعارض بين شبكتين.",
        "Advanced (Smart Lights, Watch Party Relay, Home Cache)" to "متقدم (الإضاءة الذكية، خادم المشاهدة الجماعية، التخزين المنزلي)",
        "Smart Lights Webhook URL (Home Assistant / Hue / Govee)" to "رابط Webhook للإضاءة الذكية (Home Assistant / Hue / Govee)",
        "Custom Watch Party Relay URL (defaults to https://ntfy.sh)" to "رابط خادم المشاهدة الجماعية (الافتراضي https://ntfy.sh)",
        "Home Cache Server URL (Optional LAN / NAS)" to "رابط خادم التخزين المنزلي (اختياري، LAN / NAS)",
        "Remove the saved URL" to "إزالة الرابط المحفوظ",
        "Paste a new URL to replace the saved one" to "الصق رابطًا جديدًا لاستبدال المحفوظ",
        "Clone to Another TV (Backup & Restore)" to "النسخ إلى تلفزيون آخر (نسخ احتياطي واستعادة)",
        "Export your addons & preferences to set up a 2nd TV in 10 seconds." to "صدّر إضافاتك وتفضيلاتك لإعداد تلفزيون ثانٍ في 10 ثوانٍ.",
        "Include API keys (only for your own 2nd TV)" to "تضمين مفاتيح API (لتلفزيونك الثاني فقط)",
        "Download Backup" to "تنزيل النسخة الاحتياطية",
        "Restore Backup" to "استعادة نسخة احتياطية",
        "Flight Recorder (Local Diagnostics Log)" to "مسجّل الأحداث (سجل التشخيص المحلي)",
        "View or download the last 250 playback, add-on & subtitle events. 100% local on your TV — all API keys and private URLs are automatically redacted." to
            "اعرض أو نزّل آخر 250 حدثًا للتشغيل والإضافات والترجمة. يبقى السجل على التلفزيون فقط، وتُحجب كل مفاتيح API والروابط الخاصة تلقائيًا.",
        "Open Live Log" to "فتح السجل المباشر",
        "Download Log (.txt)" to "تنزيل السجل (.txt)",
        "Keys are encrypted locally on your TV using Android Keystore AES-GCM." to "تُشفَّر المفاتيح على التلفزيون باستخدام Android Keystore AES-GCM.",
        "Not set" to "غير مضبوط",
        "Saved (••••)" to "محفوظ (••••)",
        "Connected" to "متصل",

        // Banners
        "Saved to GlassPlayer TV — Family Skip-List URL was rejected. Use a public https:// .edl or .json URL (or leave blank to clear)." to
            "$SAVED، لكن رُفض رابط قائمة التخطي. استخدم رابط https:// عامًا بصيغة .edl أو .json (أو اتركه فارغًا لمسحه).",
        "Saved to GlassPlayer TV — Still needed: paste a Debrid API key (Real-Debrid, TorBox, AllDebrid, or Premiumize) to start watching." to
            "$SAVED. المطلوب: الصق مفتاح Debrid API (Real-Debrid أو TorBox أو AllDebrid أو Premiumize) لبدء المشاهدة.",
        "Saved to GlassPlayer TV — Last step: tap Build my film source." to "$SAVED. الخطوة الأخيرة: اضغط «أنشئ مصدر الأفلام».",
        "Saved to GlassPlayer TV — Still needed: add an Addon Link so GlassPlayer can find playable streams." to
            "$SAVED. المطلوب: أضف رابط إضافة ليعثر GlassPlayer على مصادر للتشغيل.",
        "Saved to GlassPlayer TV. Ready to watch — you can return to your TV now." to "$SAVED. كل شيء جاهز، يمكنك العودة إلى التلفزيون.",
        "Film sources: ready ✓ (from your Real-Debrid)" to "مصادر الأفلام جاهزة ✓ (من حساب Real-Debrid)",
        "You already have your own addon link, so it was left as is." to "لديك رابط إضافة خاص بك، لذلك تُرك كما هو.",
        "Save your Real-Debrid API key first, then tap Build my film source." to "احفظ مفتاح Real-Debrid API أولًا، ثم اضغط «أنشئ مصدر الأفلام».",
        "Automatic film source setup is not available right now. Paste an addon link below instead." to
            "الإعداد التلقائي لمصدر الأفلام غير متاح الآن. الصق رابط إضافة بالأسفل بدلًا من ذلك.",
        "Build my film source" to "أنشئ مصدر الأفلام",
        "One tap. Uses your saved Real-Debrid key. Nothing to paste." to "بضغطة واحدة، باستخدام مفتاح Real-Debrid المحفوظ. لا حاجة إلى لصق شيء.",

        // Order
        "Order Magnet — GlassPlayer TV" to "طلب Magnet — GlassPlayer TV",
        "Order Now to Real-Debrid" to "الطلب إلى Real-Debrid",
        "Paste a magnet:?xt= URI or bare 40-char infoHash. Video files will be queued on your TV's Real-Debrid cloud." to
            "الصق رابط magnet:?xt= أو infoHash من 40 حرفًا. ستُضاف ملفات الفيديو إلى سحابة Real-Debrid.",
        "Quick Search Query" to "عبارة بحث سريعة",
        "Copy Search Query" to "نسخ عبارة البحث",
        "Magnet Link or InfoHash" to "رابط Magnet أو InfoHash",
        "magnet:?xt=urn:btih:... or 40-char infoHash" to "magnet:?xt=urn:btih:... أو infoHash من 40 حرفًا",
        "Optional Title Note" to "ملاحظة بالعنوان (اختيارية)",
        "e.g. Severance Season 2 (4K)" to "مثال: Severance Season 2 (4K)",
        "Queue on Real-Debrid" to "إضافة إلى Real-Debrid",
        "Uncached torrents stay queued in your Real-Debrid Cloud tab until ready to stream." to
            "تبقى ملفات التورنت غير المخزنة في قائمة الانتظار ضمن سحابة Real-Debrid حتى تجهز للتشغيل.",

        // Send to TV
        "Send to TV — GlassPlayer TV" to "إرسال إلى التلفزيون — GlassPlayer TV",
        "Type any movie or TV show name, or paste an IMDb (tt...) or TMDB link to open it right on your TV." to
            "اكتب اسم فيلم أو مسلسل، أو الصق رابط IMDb (tt...) أو TMDB ليفتح على التلفزيون مباشرة.",
        "Movie, Show, IMDb ID, or TMDB Link" to "فيلم أو مسلسل أو معرّف IMDb أو رابط TMDB",
        "e.g. Interstellar, tt0816692, or themoviedb.org/movie/157336" to "مثال: Interstellar أو tt0816692 أو themoviedb.org/movie/157336",
        "Play on TV" to "تشغيل على التلفزيون",
        "Works instantly over your home Wi-Fi without typing on the TV remote." to "يعمل فورًا عبر شبكة Wi-Fi المنزلية دون الكتابة بريموت التلفزيون.",

        // Remote
        "Remote — GlassPlayer TV" to "الريموت — GlassPlayer TV",
        "Live TV Remote" to "ريموت التلفزيون المباشر",
        "Second-screen playback, zero-spoiler AI, and live X-Ray cast." to "تحكم من الشاشة الثانية، وذكاء AI دون حرق الأحداث، وطاقم التمثيل مباشرة.",
        "Nothing playing on TV" to "لا شيء يعمل على التلفزيون",
        "Start a movie or episode on GlassPlayer TV" to "شغّل فيلمًا أو حلقة على GlassPlayer TV",
        "-10s" to "-10s",
        "+10s" to "+10s",
        "Play / Pause" to "تشغيل / إيقاف مؤقت",
        "What Did They Say?" to "ماذا قالوا؟",
        "Night Mode" to "الوضع الليلي",
        "Phone Voice / Ask AI (Zero-Spoiler)" to "صوت الهاتف / اسأل AI (دون حرق الأحداث)",
        "Ask about this movie so far..." to "اسأل عن الفيلم حتى الآن...",
        "Ask" to "اسأل",
        "2-House Online Watch Party" to "مشاهدة جماعية بين منزلين",
        "Sync Play, Pause & Seek with a friend in another house." to "زامِن التشغيل والإيقاف والتقديم مع صديق في منزل آخر.",
        "Friend's code (e.g. GP-ABCD-1234)" to "رمز صديقك (مثل GP-ABCD-1234)",
        "Join" to "انضمام",
        "Host New Room" to "إنشاء غرفة جديدة",
        "Leave Room" to "مغادرة الغرفة",
        "X-Ray Cast" to "طاقم التمثيل",
        "No cast info yet." to "لا توجد معلومات عن الطاقم بعد.",

        // Movie night and diagnostics
        "GlassPlayer · Movie Night Picker" to "GlassPlayer · اختيار ليلة الأفلام",
        "Loading Movie Night deck..." to "جارٍ تحميل أفلام الليلة...",
        "Flight Recorder — GlassPlayer TV" to "مسجّل الأحداث — GlassPlayer TV",
        "Flight Recorder" to "مسجّل الأحداث",
        "100% local ring buffer (last 250 events). All API keys, tokens, and private URLs are automatically redacted." to
            "سجل محلي بالكامل (آخر 250 حدثًا). تُحجب كل مفاتيح API والرموز والروابط الخاصة تلقائيًا.",
        "Loading..." to "جارٍ التحميل...",
        "Download .txt" to "تنزيل .txt",
        "Copy" to "نسخ",
        "Refresh" to "تحديث",
        "Clear" to "مسح",
        "Loading flight log..." to "جارٍ تحميل السجل...",

        // Server replies and errors
        "Not saved" to "لم يتم الحفظ",
        "Reload setup page" to "إعادة تحميل صفحة الإعداد",
        "Duplicate form field. Nothing was saved." to "حقل مكرر في النموذج. لم يُحفظ شيء.",
        LanConfigServer.STALE_FORM_MESSAGE to
            "صفحة الإعداد قديمة (تغيرت إعدادات التلفزيون بعد فتحها). أعد تحميل الصفحة وحاول مجددًا. لم يُحفظ شيء.",
        "Malformed addon list. Nothing was saved." to "قائمة الإضافات غير صالحة. لم يُحفظ شيء.",
        "Unknown addon entry. Nothing was saved." to "إضافة غير معروفة. لم يُحفظ شيء.",
        "Duplicate addon entry. Nothing was saved." to "إضافة مكررة. لم يُحفظ شيء.",
        "Cannot replace a removed addon. Nothing was saved." to "لا يمكن استبدال إضافة محذوفة. لم يُحفظ شيء.",
        "Conflicting instructions for one setting. Nothing was saved." to "تعليمات متعارضة لأحد الإعدادات. لم يُحفظ شيء.",
        "A submitted URL looks like a redacted placeholder. Credential URLs are write-only: paste the real URL or leave the field blank. Nothing was saved." to
            "أحد الروابط يبدو نصًا محجوبًا. روابط الاعتماد للكتابة فقط: الصق الرابط الحقيقي أو اترك الحقل فارغًا. لم يُحفظ شيء.",
        "Unauthorized. Scan the QR code on your TV to open an authorized session." to "غير مصرح. امسح رمز QR على التلفزيون لفتح جلسة مصرح بها.",
        "Cross-origin request blocked." to "تم حظر طلب من مصدر خارجي.",
        "Invalid Host header." to "ترويسة Host غير صالحة.",
        "Not Found" to "غير موجود",
        "Bad Request" to "طلب غير صالح",
        "Request Timeout" to "انتهت مهلة الطلب",
        "Too many headers" to "ترويسات كثيرة جدًا",
        "Header line too long" to "سطر الترويسة طويل جدًا",
        "Request body too large" to "حجم الطلب كبير جدًا",
        "Please paste a magnet link or 40-char infoHash." to "الصق رابط magnet أو infoHash من 40 حرفًا.",
        "Real-Debrid ordering is not active on this TV right now." to "الطلب من Real-Debrid غير متاح على هذا التلفزيون الآن.",
        "Queued on Real-Debrid." to "أُضيف إلى قائمة Real-Debrid.",
        "Failed to queue magnet on Real-Debrid." to "تعذرت إضافة رابط magnet إلى Real-Debrid.",
        "Please enter a movie/show name or paste an IMDb / TMDB link." to "أدخل اسم فيلم أو مسلسل، أو الصق رابط IMDb / TMDB.",
        "Send to TV is not active on this TV right now." to "الإرسال إلى التلفزيون غير متاح الآن.",
        "Sent to GlassPlayer TV." to "أُرسل إلى GlassPlayer TV.",
        "Could not open on TV." to "تعذر الفتح على التلفزيون.",
        "Unsupported or missing remote command." to "أمر الريموت مفقود أو غير مدعوم.",
        "Remote control is not active on this TV right now." to "التحكم عن بعد غير متاح على هذا التلفزيون الآن.",
        "Remote command failed." to "فشل أمر الريموت.",
        "Watch Party unavailable" to "المشاهدة الجماعية غير متاحة",
        "Failed" to "تعذر التنفيذ",
        "Invalid GlassPlayer backup file." to "ملف النسخة الاحتياطية غير صالح.",
        "Setup restored to this TV. To change more, scan the new code on your TV." to
            "تمت استعادة الإعداد على هذا التلفزيون. لتغيير المزيد، امسح الرمز الجديد على التلفزيون.",
        "This link is now used. To change anything else, scan the new code on your TV." to
            "استُخدم هذا الرابط الآن. لتغيير أي شيء آخر، امسح الرمز الجديد على التلفزيون.",
        "This setup link was already used. Scan the new code on your TV. Nothing was saved." to
            "رابط الإعداد هذا استُخدم من قبل. امسح الرمز الجديد على التلفزيون. لم يُحفظ شيء.",
        "Flight log cleared." to "تم مسح السجل.",

        // Command replies built from strings_d7_phone.xml in the TV's language (English TV, Arabic phone).
        "Enter a movie/show title, IMDb ID, or TMDB link." to "أدخل اسم فيلم أو مسلسل، أو معرّف IMDb، أو رابط TMDB.",
        "Connect a debrid provider on your TV first." to "اربط خدمة Debrid على التلفزيون أولًا.",
        "Could not queue that on your debrid service." to "تعذرت الإضافة إلى خدمة Debrid.",
        "Nothing is playing on TV" to "لا شيء يعمل على التلفزيون",
        "Toggled playback" to "تم تبديل التشغيل",
        "Rewound 10s with temp subtitles" to "رجوع 10 ثوانٍ مع ترجمة مؤقتة",
        "Rewound 10s with subtitles" to "رجوع 10 ثوانٍ مع الترجمة",
        "Toggled Night Mode" to "تم تبديل الوضع الليلي",
        "Enter a question or command" to "أدخل سؤالًا أو أمرًا",
        "Left Watch Party" to "غادرت المشاهدة الجماعية",
        "Enter a valid 8-char room code (e.g. GP-ABCD-1234)" to "أدخل رمز غرفة صالحًا من 8 أحرف (مثل GP-ABCD-1234)",
        "Unsupported Watch Party action" to "إجراء غير مدعوم للمشاهدة الجماعية",
        "External Stream" to "بث خارجي"
    )

    private val LANGUAGE_NAMES = mapOf(
        "English" to "الإنجليزية", "Arabic" to "العربية", "Spanish" to "الإسبانية", "French" to "الفرنسية",
        "German" to "الألمانية", "Portuguese" to "البرتغالية", "Italian" to "الإيطالية",
        "Japanese" to "اليابانية", "Korean" to "الكورية"
    )

    /** Strings that carry a value. */
    val PATTERNS: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("Saved \\(••••(.+)\\)") to { m -> "محفوظ (\u2066••••${m.groupValues[1]}\u2069)" },
        Regex("(\\d+) Active ✓") to { m -> "المفعّلة: ${m.groupValues[1]} ✓" },
        Regex("Film source (\\d+) \\(auto\\)") to { m -> "مصدر الأفلام ${m.groupValues[1]} (تلقائي)" },
        Regex("Saved: (.+) \\(hidden — it may contain a private token\\)") to
            { m -> "المحفوظ: \u2066${m.groupValues[1]}\u2069 (مخفي، قد يحتوي على رمز خاص)" },
        Regex("Saved to GlassPlayer TV — (\\d+) invalid addon (?:URL was|URLs were) skipped\\. Use a valid URL \\(e\\.g\\. (.+)\\)\\.") to
            { m -> "$SAVED، وتم تخطي روابط إضافات غير صالحة (${m.groupValues[1]}). استخدم رابطًا صالحًا (مثل ${m.groupValues[2]})." },
        Regex("(${LANGUAGE_NAMES.keys.joinToString("|")}) \\((\\w+)\\)") to
            { m -> "${LANGUAGE_NAMES.getValue(m.groupValues[1])} (${m.groupValues[2]})" },
        // Replies carrying a value: it is isolated as-is (FSI), so a title or query is never reworded.
        Regex("No match found for \"(.+)\"\\.") to { m -> "لا توجد نتيجة لـ \"\u2068${m.groupValues[1]}\u2069\"." },
        Regex("Sent to TV: (.+)") to { m -> "أُرسل إلى التلفزيون: \u2068${m.groupValues[1]}\u2069" },
        Regex("Ordered: (.+) \\((.+)\\)") to
            { m -> "تم الطلب: \u2068${m.groupValues[1]}\u2069 (\u2068${m.groupValues[2]}\u2069)" },
        Regex("Seeked ([+-]?\\d+s)") to { m -> "تم الانتقال \u2066${m.groupValues[1]}\u2069" },
        Regex("Sent to GlassPlayer AI: \"(.+)\"") to
            { m -> "أُرسل إلى \u2066GlassPlayer AI\u2069: \"\u2068${m.groupValues[1]}\u2069\"" },
        Regex("Unknown command: (.+)") to { m -> "أمر غير معروف: \u2068${m.groupValues[1]}\u2069" },
        Regex("Hosted Watch Party: (.+)") to { m -> "تم إنشاء المشاهدة الجماعية: \u2068${m.groupValues[1]}\u2069" },
        Regex("Joined Watch Party: (.+)") to
            { m -> "تم الانضمام إلى المشاهدة الجماعية: \u2068${m.groupValues[1]}\u2069" }
    )

    /** Phrases written by the pages' own scripts; each is matched only between quotes or tags. */
    val SCRIPT: List<Pair<String, String>> = listOf(
        "Scan the TV QR code first." to "امسح رمز QR على التلفزيون أولًا.",
        "Flight log downloaded." to "تم تنزيل السجل.",
        "Keys need approval on the TV. Press Approve on the TV, then type the code it shows here. Cancel downloads the backup without keys." to
            "تحتاج المفاتيح إلى موافقة على التلفزيون. اضغط «موافقة» على التلفزيون ثم اكتب الرمز الظاهر هنا. «إلغاء» ينزّل النسخة دون مفاتيح.",
        "Backup downloaded." to "تم تنزيل النسخة الاحتياطية.",
        "Restored!" to "تمت الاستعادة!",
        "Failed." to "تعذرت الاستعادة.",
        "Restore failed. Scan the TV QR code first." to "تعذرت الاستعادة. امسح رمز QR على التلفزيون أولًا.",
        "Copied!" to "تم النسخ!",
        "Copy Search Query" to "نسخ عبارة البحث",
        "Sent" to "تم الإرسال",
        "Failed" to "تعذر التنفيذ",
        "Connection error" to "خطأ في الاتصال",
        "Thinking..." to "جارٍ التفكير...",
        "No answer." to "لا توجد إجابة.",
        "Nothing playing on TV" to "لا شيء يعمل على التلفزيون",
        "Start a movie or episode on GlassPlayer TV" to "شغّل فيلمًا أو حلقة على GlassPlayer TV",
        "Play / Pause" to "تشغيل / إيقاف مؤقت",
        "No cast info yet." to "لا توجد معلومات عن الطاقم بعد.",
        "No cast info available." to "لا تتوفر معلومات عن الطاقم.",
        "Now Playing" to "يُعرض الآن",
        "Play" to "تشغيل",
        "Pause" to "إيقاف مؤقت",
        "Live Room: " to "الغرفة المباشرة: ",
        " — share with your friend!" to " — شاركها مع صديقك!",
        "Not in a room" to "لست في غرفة",
        "It\\'s a Match!" to "اتفقتما!",
        "▶ Play on TV" to "▶ تشغيل على التلفزيون",
        "New Round" to "جولة جديدة",
        "Open GlassPlayer Home on your TV first to load movies." to "افتح الشاشة الرئيسية في GlassPlayer على التلفزيون أولًا لتحميل الأفلام.",
        "End of deck — waiting for another phone to match!" to "انتهت القائمة، بانتظار هاتف آخر ليتفق معك!",
        "Reset Round" to "إعادة الجولة",
        "✕ Skip" to "✕ تخطي",
        "♥ Watch" to "♥ مشاهدة",
        "Launching on your TV!" to "جارٍ التشغيل على التلفزيون!",
        "Events: " to "الأحداث: ",
        "Engine: " to "المشغّل: ",
        "Last Start: " to "آخر بدء: ",
        "Warnings: " to "التحذيرات: ",
        "Errors: " to "الأخطاء: ",
        "Crashes: " to "الأعطال: ",
        "Could not load flight log. Scan the TV QR code first." to "تعذر تحميل السجل. امسح رمز QR على التلفزيون أولًا.",
        "Downloaded glassplayer-flight-log.txt" to "تم تنزيل glassplayer-flight-log.txt",
        "Copied to clipboard." to "تم النسخ إلى الحافظة.",
        "Use Download .txt on this browser." to "استخدم «تنزيل .txt» في هذا المتصفح.",
        "Flight log cleared." to "تم مسح السجل.",
        "Failed to clear log." to "تعذر مسح السجل."
    )
}
