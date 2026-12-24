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
        "Add link" to "إضافة رابط",
        "Logs" to "السجل",
        "GlassPlayer TV" to "GlassPlayer TV",
        "GlassPlayer TV Setup" to "إعداد GlassPlayer TV",
        "Open the QR code on your TV and scan it with your phone." to "اعرض رمز QR على تلفزيونك وامسحه بهاتفك.",

        // Connect, connected and spent pages
        "Connect your TV" to "اربط تلفزيونك",
        "Paste your Real-Debrid key or a film source link below." to "الصق مفتاح Real-Debrid أو رابط مصدر الأفلام بالأسفل.",
        "Paste here" to "الصق هنا",
        "Connect" to "اربط",
        "Where do I find this?" to "أين أجده؟",
        "On this phone, open" to "على هذا الهاتف، افتح",
        "real-debrid.com/apitoken" to "real-debrid.com/apitoken",
        "and sign in." to "وسجّل الدخول.",
        "Copy the long code shown on that page." to "انسخ الرمز الطويل الظاهر في تلك الصفحة.",
        "Come back here, paste it in the box and tap Connect." to "ارجع إلى هنا، والصقه في الخانة ثم اضغط «اربط».",
        "More options" to "خيارات إضافية",
        "Connected ✓, look at your TV" to "تم الربط ✓، انظر إلى تلفزيونك",
        LanConnectPages.SPENT_HEADING to "امسح الرمز على تلفزيونك مرة أخرى",
        LanConnectPages.SPENT_BODY to "هذا الرابط استُخدم من قبل أو انتهت صلاحيته.",
        LanConnectPages.GROWN_UP_HEADING to "نحتاج إلى شخص بالغ",
        LanConnectPages.GROWN_UP_BODY to "اطلب من شخص بالغ إعداد التلفزيون.",
        PHONE_EMPTY_MESSAGE to "الصق شيئًا أولًا.",
        PHONE_UNKNOWN_MESSAGE to "لم نتعرّف على ذلك. الصق مفتاح Real-Debrid أو رابط مصدر الأفلام أو نسخة إعداد احتياطية.",
        PHONE_BAD_LINK_MESSAGE to "هذا الرابط لا يعمل. انسخ الرابط كاملًا والصقه مرة أخرى.",

        // More options
        "Leave a box empty to keep what is saved." to "اترك الخانة فارغة ليبقى المحفوظ كما هو.",
        "Accounts" to "الحسابات",
        "Real-Debrid key" to "مفتاح Real-Debrid",
        "Subtitles" to "الترجمة",
        "Backup and activity log" to "النسخ الاحتياطي وسجل النشاط",
        "Advanced" to "متقدم",
        "Paste key from real-debrid.com/apitoken" to "الصق المفتاح من real-debrid.com/apitoken",
        "Watch in 4K. All profiles on your home Wi-Fi can share one key. Just do not play from two different networks at once." to
            "شاهد بدقة 4K. مفتاح واحد يكفي كل من في البيت على شبكة Wi-Fi نفسها، لكن لا تشغّلوا من شبكتين مختلفتين في الوقت نفسه.",
        "Use my own film source instead" to "استخدم مصدر أفلام خاصًا بي",
        "Film source links (optional)" to "روابط مصادر الأفلام (اختياري)",
        "None" to "لا يوجد",
        "Add film source links" to "أضف روابط مصادر أفلام",
        "Saved links stay hidden to keep them private. Untick one to remove it, or paste a new one to replace it. To add more, paste 2–3 Stremio links, one per line. If one is slow, GlassPlayer uses another." to
            "الروابط المحفوظة مخفية لخصوصيتها. ألغِ تحديد الرابط لحذفه، أو الصق رابطًا جديدًا مكانه. لإضافة المزيد الصق 2–3 روابط Stremio، كل رابط في سطر. وإن تأخر أحدها استخدم GlassPlayer غيره.",
        "Replace this link (paste a new one)" to "بدّل هذا الرابط (الصق رابطًا جديدًا)",
        "keep" to "إبقاء",
        "hidden" to "مخفي",
        "Save to TV" to "حفظ على التلفزيون",
        "TorBox key (optional)" to "مفتاح TorBox (اختياري)",
        "Optional — torbox.app/settings" to "اختياري: torbox.app/settings",
        "AllDebrid key (optional)" to "مفتاح AllDebrid (اختياري)",
        "Optional — alldebrid.com/apikeys" to "اختياري: alldebrid.com/apikeys",
        "Premiumize key (optional)" to "مفتاح Premiumize (اختياري)",
        "Optional — premiumize.me/account" to "اختياري: premiumize.me/account",
        "TMDB key or token" to "مفتاح TMDB أو رمزه",
        "Optional — free at themoviedb.org" to "اختياري: مجاني من themoviedb.org",
        "Posters and search already work. Add this for Netflix and Apple TV+ rows, trailers and film collections." to
            "الملصقات والبحث يعملان من دونه. أضفه لصفوف Netflix وApple TV+ والإعلانات ومجموعات الأفلام.",
        "OpenAI key" to "مفتاح OpenAI",
        "Optional — sk-..." to "اختياري: sk-...",
        "Adds voice, answers with no spoilers, subtitle translation and chapters." to
            "يضيف الأوامر الصوتية، وإجابات دون حرق الأحداث، وترجمة النص، والفصول.",
        "SubDL key" to "مفتاح SubDL",
        "Optional — free at subdl.com" to "اختياري: مجاني من subdl.com",
        "Gets missing subtitles in your language." to "يجلب الترجمة الناقصة بلغتك.",
        "OpenSubtitles key" to "مفتاح OpenSubtitles",
        "Optional backup subtitle key" to "مفتاح ترجمة احتياطي (اختياري)",
        "Trakt ID" to "معرّف Trakt",
        "Optional — syncs your watch history" to "اختياري: يزامن سجل مشاهدتك",
        "Trakt secret" to "الكلمة السرية لـ Trakt",
        "Optional — your Trakt secret" to "اختياري: الكلمة السرية لـ Trakt",
        "Subtitle language" to "لغة الترجمة",
        "Off (no subtitles)" to "إيقاف (دون ترجمة)",
        "Family skip-list link (.edl or .json)" to "رابط قائمة التخطي العائلية (.edl أو .json)",
        "https://example.com/movie.edl or .json" to "https://example.com/movie.edl أو .json",
        "Public https:// links only. Used when your TV skips explicit scenes." to
            "روابط https:// العامة فقط. تُستخدم عندما يتخطى تلفزيونك المشاهد غير المناسبة.",
        "Smart lights link (Home Assistant / Hue / Govee)" to "رابط الإضاءة الذكية (Home Assistant / Hue / Govee)",
        "Watch Party server link (default https://ntfy.sh)" to "رابط خادم المشاهدة الجماعية (الافتراضي https://ntfy.sh)",
        "Home server link (optional)" to "رابط خادم المنزل (اختياري)",
        "Remove the saved link" to "إزالة الرابط المحفوظ",
        "Paste a new link to replace it" to "الصق رابطًا جديدًا مكان المحفوظ",
        "Save your setup to use on a second TV." to "احفظ إعدادك لاستخدامه على تلفزيون آخر.",
        "Include keys (only for your own second TV)" to "تضمين المفاتيح (لتلفزيونك الآخر فقط)",
        "Download Backup" to "تنزيل النسخة الاحتياطية",
        "Restore Backup" to "استعادة نسخة احتياطية",
        "See what happened recently on your TV. The log stays on the TV, with keys and private links hidden." to
            "اطّلع على ما حدث مؤخرًا على تلفزيونك. يبقى السجل على التلفزيون، وتُخفى فيه المفاتيح والروابط الخاصة.",
        "Open activity log" to "افتح سجل النشاط",
        "Download log (.txt)" to "تنزيل السجل (.txt)",
        "Your keys are locked and kept on your TV." to "مفاتيحك مشفّرة ومحفوظة على تلفزيونك.",
        "Not set" to "غير مضاف",
        "Saved (••••)" to "محفوظ (••••)",
        "Connected" to "متصل",

        // Banners
        "Saved to GlassPlayer TV, but the skip-list link did not work. Use a public https:// .edl or .json link, or leave it empty." to
            "$SAVED، لكن رابط قائمة التخطي لم يعمل. استخدم رابط https:// عامًا بصيغة .edl أو .json، أو اتركه فارغًا.",
        "Saved to GlassPlayer TV. One more step: paste your Real-Debrid, TorBox, AllDebrid or Premiumize key." to
            "$SAVED. بقيت خطوة: الصق مفتاح Real-Debrid أو TorBox أو AllDebrid أو Premiumize.",
        "Saved to GlassPlayer TV. Last step: tap Build my film source." to "$SAVED. الخطوة الأخيرة: اضغط «أنشئ مصدر الأفلام».",
        "Saved to GlassPlayer TV. One more step: add a film source link so you can watch." to
            "$SAVED. بقيت خطوة: أضف رابط مصدر أفلام لتتمكن من المشاهدة.",
        "Saved to GlassPlayer TV. All set. You can go back to your TV now." to "$SAVED. كل شيء جاهز، ارجع إلى تلفزيونك.",
        "Film sources: ready ✓ (from your Real-Debrid)" to "مصادر الأفلام جاهزة ✓ (من حساب Real-Debrid)",
        "You already have your own film source, so we left it as is." to "لديك مصدر أفلام خاص بك، فتركناه كما هو.",
        "Save your Real-Debrid key first, then tap Build my film source." to "احفظ مفتاح Real-Debrid أولًا، ثم اضغط «أنشئ مصدر الأفلام».",
        "We cannot set up a film source right now. Paste a film source link below instead." to
            "لا يمكننا إعداد مصدر أفلام الآن. الصق رابط مصدر أفلام بالأسفل.",
        "Build my film source" to "أنشئ مصدر الأفلام",
        "One tap. Uses your saved Real-Debrid key. Nothing to paste." to "بضغطة واحدة، بمفتاح Real-Debrid المحفوظ. لا حاجة إلى لصق شيء.",

        // Add link
        "Add to Real-Debrid" to "إضافة إلى Real-Debrid",
        "Paste a download link to add it to your TV." to "الصق رابط التحميل لإضافته إلى تلفزيونك.",
        "Paste download link here" to "الصق رابط التحميل هنا",
        "Download link" to "رابط التحميل",
        "Title (optional)" to "العنوان (اختياري)",
        "Movie or show name" to "اسم الفيلم أو المسلسل",
        "Search text" to "نص البحث",
        "It will appear in Real-Debrid on your TV when ready." to "سيظهر في Real-Debrid على تلفزيونك عندما يجهز.",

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
        "Watch with a friend" to "شاهد مع صديق",
        "Watch together from another home." to "شاهدا معًا، كلٌّ من بيته.",
        "Room code" to "رمز الغرفة",
        "Join" to "انضمام",
        "Start room" to "افتح غرفة",
        "Leave" to "مغادرة",
        "Cast" to "طاقم التمثيل",
        "No cast info yet." to "لا توجد معلومات عن الطاقم بعد.",

        // Movie night and activity log
        "Loading movies..." to "نحمّل الأفلام...",
        "TV Log" to "سجل التلفزيون",
        "Recent TV activity. Private keys and links are hidden." to "آخر نشاط التلفزيون. المفاتيح والروابط الخاصة مخفية.",
        "Loading..." to "جارٍ التحميل...",
        "Download .txt" to "تنزيل .txt",
        "Copy" to "نسخ",
        "Refresh" to "تحديث",
        "Clear" to "مسح",
        "Loading log..." to "نحمّل السجل...",

        // Server replies and errors
        "OK" to "تم",
        "Not saved" to "لم يتم الحفظ",
        "Reload setup page" to "إعادة تحميل صفحة الإعداد",
        "Something was sent twice. Reload the page and try again. Nothing was saved." to
            "أُرسل أحد الحقول مرتين. أعد تحميل الصفحة وحاول مرة أخرى. لم يُحفظ شيء.",
        LanConfigServer.STALE_FORM_MESSAGE to
            "هذه الصفحة قديمة لأن إعدادات التلفزيون تغيّرت. أعد تحميلها وحاول مرة أخرى. لم يُحفظ شيء.",
        "The film source list could not be read. Reload the page. Nothing was saved." to
            "تعذّرت قراءة قائمة مصادر الأفلام. أعد تحميل الصفحة. لم يُحفظ شيء.",
        "That film source is no longer there. Reload the page. Nothing was saved." to
            "مصدر الأفلام هذا لم يعد موجودًا. أعد تحميل الصفحة. لم يُحفظ شيء.",
        "A film source was listed twice. Reload the page. Nothing was saved." to
            "تكرر أحد مصادر الأفلام. أعد تحميل الصفحة. لم يُحفظ شيء.",
        "Keep a film source ticked to replace it. Nothing was saved." to "أبقِ المصدر محددًا حتى تبدّله. لم يُحفظ شيء.",
        "Remove a link or replace it, not both. Nothing was saved." to "احذف الرابط أو بدّله، لا الاثنين معًا. لم يُحفظ شيء.",
        "One link is only a hidden stand-in. Paste the real link or leave the box empty. Nothing was saved." to
            "أحد الروابط ليس رابطًا حقيقيًا بل نص مخفي. الصق الرابط الحقيقي أو اترك الخانة فارغة. لم يُحفظ شيء.",
        "Scan the code on your TV to open this page." to "امسح الرمز على تلفزيونك لفتح هذه الصفحة.",
        "Cross-origin request blocked." to "تم حظر طلب من مصدر خارجي.",
        "Invalid Host header." to "طلب غير صالح.",
        "Not Found" to "غير موجود",
        "Bad Request" to "طلب غير صالح",
        "Request Timeout" to "انتهت مهلة الطلب",
        "Too many headers" to "ترويسات كثيرة جدًا",
        "Header line too long" to "سطر الترويسة طويل جدًا",
        "Request body too large" to "حجم الطلب كبير جدًا",
        "Paste a download link first, then try again." to "الصق رابط التحميل أولًا ثم حاول مرة أخرى.",
        "The TV is not ready. Open GlassPlayer on your TV and try again." to
            "التلفزيون غير جاهز. افتح GlassPlayer على تلفزيونك وحاول مرة أخرى.",
        "Added to Real-Debrid." to "تمت الإضافة إلى Real-Debrid.",
        "Could not add that link. Check it and try again." to "تعذّرت إضافة الرابط. تأكد منه وحاول مرة أخرى.",
        "The TV is not ready to play. Open GlassPlayer and try again." to
            "التلفزيون غير جاهز للتشغيل. افتح GlassPlayer وحاول مرة أخرى.",
        "Sent to GlassPlayer TV." to "أُرسل إلى GlassPlayer TV.",
        "Could not open it on the TV. Try again." to "تعذّر فتحه على التلفزيون. حاول مرة أخرى.",
        "That button did not work. Try again." to "لم ينجح أمر الريموت. حاول مرة أخرى.",
        "The remote is not ready. Open GlassPlayer on your TV." to "الريموت غير جاهز. افتح GlassPlayer على تلفزيونك.",
        "That did not work. Try again." to "لم ينجح ذلك. حاول مرة أخرى.",
        "Watch Party is not ready. Try again." to "المشاهدة الجماعية غير جاهزة. حاول مرة أخرى.",
        BAD_BACKUP_MESSAGE to "هذه ليست نسخة احتياطية من GlassPlayer. اختر الملف الذي حفظته.",
        "Setup restored to this TV. To change more, scan the new code on your TV." to
            "استعدنا الإعداد على هذا التلفزيون. لتغيير شيء آخر، امسح الرمز الجديد على التلفزيون.",
        "This link is now used. To change anything else, scan the new code on your TV." to
            "استُخدم هذا الرابط الآن. لتغيير أي شيء آخر، امسح الرمز الجديد على التلفزيون.",
        "This setup link was already used. Scan the new code on your TV. Nothing was saved." to
            "رابط الإعداد هذا استُخدم من قبل. امسح الرمز الجديد على التلفزيون. لم يُحفظ شيء.",
        "Flight log cleared." to "تم مسح السجل.",
        LanRefusal.KIDS.message to "وضع الأطفال مفعّل. أوقفه من التلفزيون لتنفيذ ذلك.",
        LanRefusal.STALE.message to "حاول مرة أخرى",
        LanRefusal.LOCKED.message to "افتح قفل الملف الشخصي من التلفزيون أولًا.",

        // Command replies built from strings_d7_phone.xml in the TV's language (English TV, Arabic phone).
        "Enter a movie/show title, IMDb ID, or TMDB link." to "أدخل اسم فيلم أو مسلسل، أو معرّف IMDb، أو رابط TMDB.",
        "Connect Real-Debrid on your TV first." to "اربط Real-Debrid على تلفزيونك أولًا.",
        "Couldn't add that to your account. Try again." to "تعذّرت الإضافة إلى حسابك. حاول مرة أخرى.",
        "Nothing is playing on TV" to "لا شيء يعمل على التلفزيون",
        "Played or paused" to "تم التشغيل أو الإيقاف المؤقت",
        "Rewound 10s with temp subtitles" to "رجعنا 10 ثوانٍ مع ترجمة مؤقتة",
        "Rewound 10s with subtitles" to "رجعنا 10 ثوانٍ مع الترجمة",
        "Night mode changed" to "تغيّر الوضع الليلي",
        "Enter a question or command" to "اكتب سؤالًا أو أمرًا",
        "Left Watch Party" to "غادرت المشاهدة الجماعية",
        "Enter the 8-character room code (like GP-ABCD-1234)" to "أدخل رمز الغرفة من 8 أحرف (مثل GP-ABCD-1234)",
        "That can't be done in Watch Party" to "لا يمكن ذلك في المشاهدة الجماعية",
        "External video" to "فيديو خارجي",

        // A failed order is worded from the error_* resources (English for a phone), so they are needed here too.
        "No connection. Check your internet and try again." to "لا يوجد اتصال. تأكد من الإنترنت وحاول مرة أخرى.",
        "Your account key didn't work. Check it in Settings." to "مفتاح حسابك لم يعمل. تأكد منه في الإعدادات.",
        "This account is in use on another network. Stop it there and try again." to
            "حسابك مستخدم الآن من شبكة أخرى. أوقف التشغيل هناك وحاول مرة أخرى.",
        "Your account is busy. Wait a moment and try again." to "حسابك مشغول. انتظر قليلًا وحاول مرة أخرى.",
        "This is taking too long. Try again or pick another version." to "الأمر يستغرق وقتًا طويلًا. حاول مرة أخرى أو اختر نسخة أخرى.",
        "Nothing here can play. Pick another version." to "لا يوجد هنا ما يمكن تشغيله. اختر نسخة أخرى.",
        "Real-Debrid is playing on another network (mobile data, another home or a VPN). Stop it there, or add a Backup Key in Settings. (error 9)" to
            "حساب Real-Debrid يشغّل الآن من شبكة أخرى (بيانات الهاتف أو بيت آخر أو VPN). أوقف التشغيل هناك، أو أضف مفتاحًا احتياطيًا في الإعدادات. (خطأ 9)",
        "Real-Debrid is signed out. Reconnect it in Settings." to "انقطع ربط Real-Debrid. أعد ربطه من الإعدادات.",
        "Too many Real-Debrid downloads at once. Wait a while and try again." to
            "تنزيلات كثيرة في Real-Debrid في وقت واحد. انتظر قليلًا وحاول مرة أخرى."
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
        Regex("Saved: (.+) \\(hidden to keep it private\\)") to
            { m -> "المحفوظ: \u2066${m.groupValues[1]}\u2069 (مخفي لخصوصيته)" },
        Regex("Saved to GlassPlayer TV\\. (\\d+) film source (?:link was|links were) skipped\\. Paste the whole link, like (.+)\\.") to
            { m -> "$SAVED. روابط مصادر لم تُحفظ: ${m.groupValues[1]}. الصق الرابط كاملًا، مثل ${m.groupValues[2]}." },
        Regex("(${LANGUAGE_NAMES.keys.joinToString("|")}) \\((\\w+)\\)") to
            { m -> "${LANGUAGE_NAMES.getValue(m.groupValues[1])} (${m.groupValues[2]})" },
        // Replies carrying a value: it is isolated as-is (FSI), so a title or query is never reworded.
        Regex("Nothing found for \"(.+)\"\\. Try another title\\.") to
            { m -> "لم نجد شيئًا لـ \"\u2068${m.groupValues[1]}\u2069\". جرّب عملًا آخر." },
        Regex("Sent to TV: (.+)") to { m -> "أُرسل إلى التلفزيون: \u2068${m.groupValues[1]}\u2069" },
        Regex("Added: (.+) \\((.+)\\)") to
            { m -> "أُضيف: \u2068${m.groupValues[1]}\u2069 (\u2068${m.groupValues[2]}\u2069)" },
        Regex("Your account service is down \\(HTTP (\\d+)\\)\\. Try again later\\.") to
            { m -> "خدمة حسابك متوقفة (\u2066HTTP ${m.groupValues[1]}\u2069). حاول لاحقًا." },
        Regex("Your account didn't respond \\(HTTP (\\d+)\\)\\. Try again\\.") to
            { m -> "لم يستجب حسابك (\u2066HTTP ${m.groupValues[1]}\u2069). حاول مرة أخرى." },
        Regex("Jumped ([+-]?\\d+s)") to { m -> "تم الانتقال \u2066${m.groupValues[1]}\u2069" },
        Regex("Sent to GlassPlayer: \"(.+)\"") to
            { m -> "أُرسل إلى \u2066GlassPlayer\u2069: \"\u2068${m.groupValues[1]}\u2069\"" },
        Regex("The remote doesn't know that: (.+)") to { m -> "الريموت لا يعرف هذا الأمر: \u2068${m.groupValues[1]}\u2069" },
        Regex("Hosted Watch Party: (.+)") to { m -> "تم إنشاء المشاهدة الجماعية: \u2068${m.groupValues[1]}\u2069" },
        Regex("Joined Watch Party: (.+)") to
            { m -> "تم الانضمام إلى المشاهدة الجماعية: \u2068${m.groupValues[1]}\u2069" }
    )

    /** Phrases written by the pages' own scripts; each is matched only between quotes or tags. */
    val SCRIPT: List<Pair<String, String>> = listOf(
        "Scan the code on your TV first." to "امسح الرمز على تلفزيونك أولًا.",
        "Log downloaded." to "تم تنزيل السجل.",
        "Keys need approval on the TV. Press Approve on the TV, then type the code it shows here. Cancel downloads the backup without keys." to
            "تحتاج المفاتيح إلى موافقة على التلفزيون. اضغط «موافقة» على التلفزيون ثم اكتب الرمز الظاهر هنا. «إلغاء» ينزّل النسخة دون مفاتيح.",
        "Backup downloaded." to "تم تنزيل النسخة الاحتياطية.",
        "Restored." to "تمت الاستعادة.",
        "Could not restore. Try again." to "تعذّرت الاستعادة. حاول مرة أخرى.",
        "Could not restore. Scan the code on your TV again." to "تعذّرت الاستعادة. امسح الرمز على تلفزيونك مرة أخرى.",
        "Copied" to "تم النسخ",
        "Copy" to "نسخ",
        "Sent" to "تم الإرسال",
        "That did not work. Try again." to "لم ينجح ذلك. حاول مرة أخرى.",
        "Could not reach the TV. Try again." to "تعذّر الوصول إلى التلفزيون. حاول مرة أخرى.",
        "Thinking..." to "نفكّر...",
        "No answer. Try again." to "لا توجد إجابة. حاول مرة أخرى.",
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
        "It\\'s a match" to "اتفقتما",
        "Play on TV" to "تشغيل على التلفزيون",
        "New round" to "جولة جديدة",
        "Open GlassPlayer on your TV first to load movies." to "افتح GlassPlayer على تلفزيونك أولًا لتحميل الأفلام.",
        "No more movies — waiting for a match." to "انتهت الأفلام، بانتظار التوافق.",
        "Start over" to "البدء من جديد",
        "Skip" to "تخطي",
        "Watch" to "مشاهدة",
        "Starting on your TV." to "نشغّله على تلفزيونك.",
        "Events: " to "الأحداث: ",
        "Player: " to "المشغّل: ",
        "Last start: " to "آخر بدء: ",
        " ms" to " مللي ثانية",
        "Warnings: " to "التحذيرات: ",
        "Errors: " to "الأخطاء: ",
        "Crashes: " to "الأعطال: ",
        "Could not load log. Scan the code on your TV again." to "تعذّر تحميل السجل. امسح الرمز على تلفزيونك مرة أخرى.",
        "Copied." to "تم النسخ.",
        "Use Download .txt on this browser." to "استخدم «تنزيل .txt» في هذا المتصفح.",
        "Log cleared." to "تم مسح السجل.",
        "Could not clear the log. Try again." to "تعذّر مسح السجل. حاول مرة أخرى."
    )
}
