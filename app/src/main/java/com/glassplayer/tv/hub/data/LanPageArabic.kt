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
        "GlassPlayer TV" to "GlassPlayer TV",
        "GlassPlayer TV Setup" to "إعداد GlassPlayer TV",
        "Open the QR code on your TV and scan it with your phone." to "افتح رمز QR على تلفزيونك وامسحه بهاتفك.",

        // Connect, connected and spent pages
        "Connect your TV" to "اربط تلفزيونك",
        "Paste your Real-Debrid key or a film source link below." to "الصق مفتاح Real-Debrid أو رابط مصدر الأفلام بالأسفل.",
        "Paste here" to "الصق هنا",
        "Connect" to "اربط",
        "Where do I find this?" to "أين أجد هذا؟",
        "On this phone, open" to "على هذا الهاتف، افتح",
        "real-debrid.com/apitoken" to "real-debrid.com/apitoken",
        "and sign in." to "وسجّل الدخول.",
        "Copy the long code shown on that page." to "انسخ الرمز الطويل الظاهر في تلك الصفحة.",
        "Come back here, paste it in the box and tap Connect." to "ارجع إلى هنا، والصقه في الخانة ثم اضغط «اربط».",
        "More options" to "خيارات إضافية",
        "Connected ✓, look at your TV" to "تم الربط ✓، انظر إلى تلفزيونك",
        LanConnectPages.SPENT_HEADING to "امسح الرمز على تلفزيونك مرة أخرى",
        LanConnectPages.SPENT_BODY to "هذا الرابط استُخدم من قبل أو انتهت صلاحيته.",
        PHONE_EMPTY_MESSAGE to "الصق شيئًا أولًا.",
        PHONE_UNKNOWN_MESSAGE to "لم نتعرّف على ذلك. الصق مفتاح Real-Debrid أو رابط مصدر الأفلام أو نسخة إعداد احتياطية.",
        PHONE_BAD_LINK_MESSAGE to "هذا الرابط لا يعمل. انسخ الرابط كاملًا والصقه مرة أخرى.",

        // More options
        "Blank fields keep saved values." to "الحقول الفارغة تُبقي القيم المحفوظة.",
        "Accounts" to "الحسابات",
        "Real-Debrid API Key" to "مفتاح Real-Debrid API",
        "Subtitles" to "الترجمة",
        "Backup & diagnostics" to "النسخ الاحتياطي والتشخيص",
        "Advanced" to "متقدم",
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
        "TorBox API Key (Optional — Multi-IP)" to "مفتاح TorBox API (اختياري، عدة عناوين IP)",
        "Optional — torbox.app/settings" to "اختياري: torbox.app/settings",
        "AllDebrid API Key (Optional — Backup Cache)" to "مفتاح AllDebrid API (اختياري، تخزين احتياطي)",
        "Optional — alldebrid.com/apikeys" to "اختياري: alldebrid.com/apikeys",
        "Premiumize API Key (Optional — Rare & Usenet Cache)" to "مفتاح Premiumize API (اختياري، للمحتوى النادر)",
        "Optional — premiumize.me/account" to "اختياري: premiumize.me/account",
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
        "Trakt OAuth Client Secret" to "سر عميل Trakt",
        "Preferred Subtitle Language" to "لغة الترجمة المفضلة",
        "Off (no subtitles)" to "إيقاف (بدون ترجمة)",
        "Family Safe Mode Skip-List URL (.edl or .json)" to "رابط قائمة التخطي لوضع العائلة الآمن (.edl أو .json)",
        "https://example.com/movie.edl or .json" to "https://example.com/movie.edl أو .json",
        "Public https:// URL only. Used when Auto-Skip Marked Explicit Scenes is enabled on your TV." to
            "روابط https:// العامة فقط. يُستخدم عند تفعيل التخطي التلقائي للمشاهد الصريحة على التلفزيون.",
        "Smart Lights Webhook URL (Home Assistant / Hue / Govee)" to "رابط الإضاءة الذكية (Home Assistant / Hue / Govee)",
        "Custom Watch Party Relay URL (defaults to https://ntfy.sh)" to "رابط خادم المشاهدة الجماعية (الافتراضي https://ntfy.sh)",
        "Home Cache Server URL (Optional LAN / NAS)" to "رابط خادم التخزين المنزلي (اختياري، LAN / NAS)",
        "Remove the saved URL" to "إزالة الرابط المحفوظ",
        "Paste a new URL to replace the saved one" to "الصق رابطًا جديدًا لاستبدال المحفوظ",
        "Export your addons & preferences to set up a 2nd TV in 10 seconds." to "صدّر إضافاتك وتفضيلاتك لإعداد تلفزيون ثانٍ في 10 ثوانٍ.",
        "Include API keys (only for your own 2nd TV)" to "تضمين مفاتيح API (لتلفزيونك الثاني فقط)",
        "Download Backup" to "تنزيل النسخة الاحتياطية",
        "Restore Backup" to "استعادة نسخة احتياطية",
        "View or download the last 250 playback, add-on & subtitle events. 100% local on your TV — all API keys and private URLs are automatically redacted." to
            "اعرض أو نزّل آخر 250 حدثًا للتشغيل والإضافات والترجمة. يبقى السجل على التلفزيون فقط، وتُحجب كل مفاتيح API والروابط الخاصة تلقائيًا.",
        "Open Live Log" to "فتح السجل المباشر",
        "Download Log (.txt)" to "تنزيل السجل (.txt)",
        "Keys are encrypted locally on your TV using Android Keystore AES-GCM." to "تُشفَّر المفاتيح محليًا على التلفزيون.",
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
        "Add to Real-Debrid" to "إضافة إلى Real-Debrid",
        "Paste a magnet link below to add it to your TV." to "الصق رابط التحميل بالأسفل لإضافته إلى تلفزيونك.",
        "Paste magnet link here" to "الصق رابط التحميل هنا",
        "Magnet link" to "رابط التحميل",
        "Title note (optional)" to "اسم العنوان (اختياري)",
        "Movie or show name" to "اسم الفيلم أو المسلسل",
        "Search text" to "نص البحث",
        "It will appear in Real-Debrid on your TV when ready." to "سيظهر في Real-Debrid على تلفزيونك عندما يصبح جاهزًا.",

        // Send to TV
        "Type a movie or show name, or paste an IMDb or TMDB link." to "اكتب اسم فيلم أو مسلسل، أو الصق رابط IMDb أو TMDB.",
        "Play on TV" to "تشغيل على التلفزيون",

        // Remote
        "Control what is playing on your TV." to "تحكّم بما يُعرض على تلفزيونك.",
        "Nothing playing on TV" to "لا شيء يعمل على التلفزيون",
        "Start a movie or episode on your TV" to "شغّل فيلمًا أو حلقة على تلفزيونك",
        "-10s" to "-10s",
        "+10s" to "+10s",
        "Play / Pause" to "تشغيل / إيقاف مؤقت",
        "What did they say?" to "ماذا قالوا؟",
        "Night mode" to "الوضع الليلي",
        "Ask about this movie" to "اسأل عن هذا الفيلم",
        "Ask" to "اسأل",
        "Watch with a friend" to "المشاهدة مع صديق",
        "Watch together from another home." to "شاهد معًا من منزل آخر.",
        "Room code" to "رمز الغرفة",
        "Join" to "انضمام",
        "Start room" to "بدء غرفة",
        "Leave" to "مغادرة",
        "Cast" to "طاقم التمثيل",
        "No cast info yet." to "لا توجد معلومات عن الطاقم بعد.",

        // Movie night and diagnostics
        "Loading movies..." to "جارٍ تحميل الأفلام...",
        "TV Log" to "سجل التلفزيون",
        "Recent TV activity. Private keys and links are hidden." to "آخر نشاط التلفزيون. المفاتيح والروابط الخاصة مخفية.",
        "Loading..." to "جارٍ التحميل...",
        "Download .txt" to "تنزيل .txt",
        "Copy" to "نسخ",
        "Refresh" to "تحديث",
        "Clear" to "مسح",
        "Loading log..." to "جارٍ تحميل السجل...",

        // Server replies and errors
        "OK" to "تم",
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
        "Invalid Host header." to "طلب غير صالح.",
        "Not Found" to "غير موجود",
        "Bad Request" to "طلب غير صالح",
        "Request Timeout" to "انتهت مهلة الطلب",
        "Too many headers" to "ترويسات كثيرة جدًا",
        "Header line too long" to "سطر الترويسة طويل جدًا",
        "Request body too large" to "حجم الطلب كبير جدًا",
        "Please paste a magnet link or 40-char infoHash." to "الصق رابط التحميل أولًا.",
        "Real-Debrid ordering is not active on this TV right now." to "الطلب من Real-Debrid غير متاح على هذا التلفزيون الآن.",
        "Queued on Real-Debrid." to "أُضيف إلى قائمة Real-Debrid.",
        "Failed to queue magnet on Real-Debrid." to "تعذرت إضافة الرابط إلى Real-Debrid.",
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
        // A failed order is worded from the error_* resources (English for a phone), so they are needed here too.
        "No connection. Check your internet and try again." to "لا يوجد اتصال. تأكد من الإنترنت وحاول مرة أخرى.",
        "Check your debrid API key in Settings." to "تأكد من مفتاح خدمة debrid في الإعدادات.",
        "This debrid key is in use on another network. Stop that stream and try again." to
            "مفتاح debrid مستخدم على شبكة أخرى. أوقف التشغيل هناك وحاول مرة أخرى.",
        "Debrid rate limit reached. Please try again in a moment." to "وصلت إلى حد طلبات debrid. حاول بعد قليل.",
        "The stream took too long. Retry or pick another source." to "تأخر تجهيز النسخة. أعد المحاولة أو اختر مصدراً آخر.",
        "No playable stream found. Pick another source." to "لم نجد نسخة صالحة للتشغيل. اختر مصدراً آخر.",
        "This Real-Debrid key is streaming from another network (mobile data, another home or a VPN). Stop that stream, or add a Backup Key in Settings. (error 9)" to
            "مفتاح Real-Debrid يشغّل الآن من شبكة أخرى (بيانات الهاتف أو بيت آخر أو VPN). أوقف التشغيل هناك، أو أضف مفتاحاً احتياطياً في الإعدادات. (خطأ 9)",
        "Real-Debrid is not connected or the key expired. Reconnect it in Settings." to
            "خدمة Real-Debrid غير متصلة أو انتهى المفتاح. أعد ربطها من الإعدادات.",
        "Too many active Real-Debrid downloads." to "عدد كبير من التنزيلات النشطة في Real-Debrid.",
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
        Regex("The debrid service is unavailable \\(HTTP (\\d+)\\)\\.") to
            { m -> "خدمة \u2066debrid\u2069 غير متاحة (\u2066HTTP ${m.groupValues[1]}\u2069)." },
        Regex("Debrid request failed \\(HTTP (\\d+)\\)\\.") to
            { m -> "فشل طلب \u2066debrid\u2069 (\u2066HTTP ${m.groupValues[1]}\u2069)." },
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
        "Copy" to "نسخ",
        "Sent" to "تم الإرسال",
        "Failed" to "تعذر التنفيذ",
        "Connection error" to "خطأ في الاتصال",
        "Thinking..." to "جارٍ التفكير...",
        "No answer." to "لا توجد إجابة.",
        "Nothing playing on TV" to "لا شيء يعمل على التلفزيون",
        "Start a movie or episode on your TV" to "شغّل فيلمًا أو حلقة على تلفزيونك",
        "Play / Pause" to "تشغيل / إيقاف مؤقت",
        "No cast info yet." to "لا توجد معلومات عن الطاقم بعد.",
        "No cast info available." to "لا تتوفر معلومات عن الطاقم.",
        "Now Playing" to "يُعرض الآن",
        "Play" to "تشغيل",
        "Pause" to "إيقاف مؤقت",
        "Room code: " to "رمز الغرفة: ",
        " — share with your friend" to " — شاركه مع صديقك",
        "Not in a room" to "لست في غرفة",
        "It\\'s a match!" to "اتفقتما!",
        "Play on TV" to "تشغيل على التلفزيون",
        "New round" to "جولة جديدة",
        "Open GlassPlayer on your TV first to load movies." to "افتح GlassPlayer على تلفزيونك أولًا لتحميل الأفلام.",
        "No more movies — waiting for a match." to "انتهت الأفلام، بانتظار التوافق.",
        "Start over" to "البدء من جديد",
        "Skip" to "تخطي",
        "Watch" to "مشاهدة",
        "Starting on your TV." to "جارٍ التشغيل على تلفزيونك.",
        "Events: " to "الأحداث: ",
        "Engine: " to "المشغّل: ",
        "Last start: " to "آخر بدء: ",
        " ms" to " مللي ثانية",
        "Warnings: " to "التحذيرات: ",
        "Errors: " to "الأخطاء: ",
        "Crashes: " to "الأعطال: ",
        "Could not load log. Scan the code on your TV again." to "تعذر تحميل السجل. امسح الرمز على تلفزيونك مرة أخرى.",
        "Downloaded log." to "تم تنزيل السجل.",
        "Copied." to "تم النسخ.",
        "Use Download .txt on this browser." to "استخدم «تنزيل .txt» في هذا المتصفح.",
        "Log cleared." to "تم مسح السجل.",
        "Could not clear log." to "تعذر مسح السجل."
    )
}
