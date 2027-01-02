-- The controls of AnantPlayer on Windows, laid out like YouTube's player: a thin seek bar over the whole width, under it
-- play, next, the volume and the time on the left, and the subtitles, settings, lock, picture size and full screen on
-- the right; the title is at the top left. (The Android player has the same: PlayerActivity.fitChips.) Its buttons open
-- small lists above them.
-- The icons are the Material ones in the font that the uosc player skin ships.
--
-- The app (desktop/app/src/player.rs) talks to it with script messages:
--   ap-info <title> <line>     what plays, and the smaller line under it (episode, site)
--   ap-skip <kind> <seconds>   offer to skip an intro; without arguments the offer goes
--   ap-search <json>           the sites being asked for the language: {name, at, of, sites: [[site, how far]]}, or empty
--   ap-language <set> <looking> <from>   the audio language set, the one looked for, the site the film came from
--   ap-subs <json>             the site's own subtitle files by name, and the subtitle language set
--   ap-online <json>           the subtitles found online: [{name, urls}] with your language first
--   ap-can <names>             the app's buttons that make sense for this video: "prev next servers download cast"
-- and the buttons answer with `script-message anantplay <action>`.

local mp = require 'mp'
local assdraw = require 'mp.assdraw'
local utils = require 'mp.utils'

-- colours as ASS wants them: BBGGRR
local ACCENT, TEXT, MUTED, DARK = '5C3BFF', 'F7F5F5', 'ABA1A1', '0E0B0B'
local HIDE_AFTER = 2.5
local FONT = mp.get_property('platform') == 'windows' and 'Segoe UI' or 'sans-serif'

local overlay = mp.create_osd_overlay('ass-events')
local state = { title = '', line = '', skip = nil, can = {}, shown = false, until_ = 0, mx = -1, my = -1, over = nil, drag = nil, list = nil, starting = true }
local prop = {}       -- mpv properties the bar shows, by name
local spots = {}      -- what can be clicked right now: {id, x0, y0, x1, y1, tip, act}
local W, H, S = 0, 0, 1

local function clock(t)
	t = math.max(0, math.floor(t or 0))
	local h, m, s = math.floor(t / 3600), math.floor(t / 60) % 60, t % 60
	return h > 0 and string.format('%d:%02d:%02d', h, m, s) or string.format('%d:%02d', m, s)
end

local function clean(s) return (tostring(s or ''):gsub('\\', '\\\226\129\160'):gsub('{', '\\{'):gsub('\n', ' ')) end

-- ---- drawing ----

local ass

local function begin(colour, alpha)
	ass:new_event()
	ass:pos(0, 0)
	ass:append(string.format('{\\an7\\bord0\\shad0\\1c&H%s&\\1a&H%02X&}', colour, math.floor(255 * (1 - alpha) + 0.5)))
	ass:draw_start()
end

local function rect(x0, y0, x1, y1, colour, alpha, radius)
	begin(colour, alpha or 1)
	if radius and radius > 0 then ass:round_rect_cw(x0, y0, x1, y1, radius) else ass:rect_cw(x0, y0, x1, y1) end
	ass:draw_stop()
end

local function text(x, y, s, o)
	ass:new_event()
	local clip = o.clip and string.format('\\clip(%d,%d,%d,%d)', o.clip[1], o.clip[2], o.clip[3], o.clip[4]) or ''
	ass:append(string.format('{\\an%d\\pos(%.1f,%.1f)\\fn%s\\fs%.1f\\b%d\\bord0\\shad0\\q2\\1c&H%s&\\1a&H%02X&%s}', o.an or 4, x, y,
		o.font or FONT, o.size, o.bold and 1 or 0, o.colour or TEXT, math.floor(255 * (1 - (o.alpha or 1)) + 0.5), clip))
	ass:append(clean(s))
end

local function icon(name, x, y, size, colour, alpha) text(x, y, name, { an = 5, font = 'MaterialIconsRound-Regular', size = size, colour = colour, alpha = alpha }) end

local function spot(id, x0, y0, x1, y1, tip, act) spots[#spots + 1] = { id = id, x0 = x0, y0 = y0, x1 = x1, y1 = y1, tip = tip, act = act } end

local function app(action) return function() mp.commandv('script-message', 'anantplay', action) end end

local function button(id, name, x, y, tip, act, size)
	local r = 20 * S
	if state.over == id then rect(x - r, y - r, x + r, y + r, 'FFFFFF', 0.13, 8 * S) end
	icon(name, x, y, (size or 24) * S)
	spot(id, x - r, y - r, x + r, y + r, tip, act)
end

local function tracks(kind)
	local out = {}
	for _, t in ipairs(prop['track-list'] or {}) do if t.type == kind and not t.albumart then out[#out + 1] = t end end
	return out
end

-- a few words in the middle at the top: mpv's own message would stand on the title
local redraw, note_timer
local function say(words, seconds)
	state.note = words
	if note_timer then note_timer:kill() end
	note_timer = mp.add_timeout(seconds, function() state.note = nil; redraw() end)
	redraw()
end
mp.register_script_message('ap-say', function(words, ms) say(words, (tonumber(ms) or 2000) / 1000) end)

-- a turning ring, as dots with a tail. It has a picture of its own, so that only the ring is drawn again and again
local ring_overlay, ring_timer = mp.create_osd_overlay('ass-events'), nil
ring_overlay.z = 10
local function ring(x, y, r, dot)
	local turn = mp.get_time() * 1.1 % 1
	for i = 0, 35 do
		local a = (turn + i / 48) * 2 * math.pi
		rect(x + math.cos(a) * r - dot, y + math.sin(a) * r - dot, x + math.cos(a) * r + dot, y + math.sin(a) * r + dot, TEXT, ((i + 1) / 36) ^ 1.5, dot)
	end
end

-- from the press of Play until the picture is there, and whenever the film waits for more
local function waiting() return state.starting or prop['paused-for-cache'] end

local function draw_rings()
	local big, small = waiting(), state.search
	if W <= 0 or not (big or small) then
		if ring_timer then ring_timer:kill(); ring_timer = nil; ring_overlay:remove() end
		return
	end
	local bar = ass
	ass = assdraw.ass_new()
	if big then
		ring(W / 2, H / 2, 27 * S, 2.6 * S)
		if state.starting then text(W / 2, H / 2 + 54 * S, 'Starting the video', { size = 17 * S, an = 5, bold = true }) end
	end
	if small and state.search.x then ring(state.search.x, state.search.y, 9 * S, 1.3 * S) end
	ring_overlay.res_x, ring_overlay.res_y, ring_overlay.data = W, H, ass.text
	ring_overlay:update()
	ass = bar
	if not ring_timer then ring_timer = mp.add_periodic_timer(0.05, draw_rings) end
end

-- the pill while other sites are asked for your audio language: which ones, and how far each is
local function search_top() return (state.shown and 92 or 24) * S end
local function search_pill()
	local s = state.search
	if not s or state.locked then
		if s then s.x = nil end
		return
	end
	local head = 'Finding ' .. s.name .. ' audio' .. (s.at > 0 and '  ·  ' .. s.at .. ' of ' .. s.of .. ' sites' or '')
	local parts = {}
	for _, v in ipairs(s.sites) do parts[#parts + 1] = v[1] .. ': ' .. v[2] end
	local below = #parts > 0 and table.concat(parts, '   ·   ') or 'Choosing the sites'
	local w = math.min(W - 32 * S, math.max((110 + 8.6 * #head) * S, (110 + 7.4 * #below) * S))
	local x0, y0, h = W / 2 - w / 2, search_top(), 54 * S
	rect(x0, y0, x0 + w, y0 + h, '1C1717', 0.92, h / 2)
	s.x, s.y = x0 + 30 * S, y0 + h / 2
	local clip = { x0, y0, x0 + w - 48 * S, y0 + h }
	text(x0 + 54 * S, y0 + 18 * S, head, { size = 16 * S, bold = true, clip = clip })
	text(x0 + 54 * S, y0 + 37 * S, below, { size = 14 * S, colour = 'DDD8D8', clip = clip })
	local cx, cy = x0 + w - 27 * S, y0 + h / 2
	if state.over == 'stop' then rect(cx - 16 * S, cy - 16 * S, cx + 16 * S, cy + 16 * S, 'FFFFFF', 0.13, 16 * S) end
	icon('close', cx, cy, 20 * S)
	spot('stop', cx - 18 * S, cy - 18 * S, cx + 18 * S, cy + 18 * S, 'Stop looking', function() mp.commandv('script-message', 'anantplay', 'language', 'stop') end)
end

local function draw_note()
	if not state.note then return end
	local w = (36 + 8.6 * #state.note) * S
	local y = state.search and search_top() + 62 * S or 92 * S
	rect(W / 2 - w / 2, y, W / 2 + w / 2, y + 38 * S, '1C1717', 0.92, 19 * S)
	text(W / 2, y + 19 * S, state.note, { size = 16.5 * S, an = 5, bold = true })
end

-- ---- the small lists: {name, note, on, act} per row ----

local LANG = { en = 'English', eng = 'English', hi = 'Hindi', hin = 'Hindi', es = 'Spanish', spa = 'Spanish', fr = 'French', fre = 'French', fra = 'French', de = 'German', ger = 'German', deu = 'German',
	pt = 'Portuguese', por = 'Portuguese', it = 'Italian', ita = 'Italian', ja = 'Japanese', jpn = 'Japanese', ko = 'Korean', kor = 'Korean', zh = 'Chinese', chi = 'Chinese', zho = 'Chinese',
	ar = 'Arabic', ara = 'Arabic', ru = 'Russian', rus = 'Russian', ta = 'Tamil', tam = 'Tamil', te = 'Telugu', tel = 'Telugu', id = 'Indonesian', ind = 'Indonesian', tr = 'Turkish', tur = 'Turkish',
	ml = 'Malayalam', mal = 'Malayalam', kn = 'Kannada', kan = 'Kannada', bn = 'Bengali', ben = 'Bengali', mr = 'Marathi', mar = 'Marathi', gu = 'Gujarati', guj = 'Gujarati', pa = 'Punjabi', pan = 'Punjabi',
	ur = 'Urdu', urd = 'Urdu', nl = 'Dutch', nld = 'Dutch', dut = 'Dutch', pl = 'Polish', pol = 'Polish', uk = 'Ukrainian', ukr = 'Ukrainian', cs = 'Czech', ces = 'Czech', cze = 'Czech',
	ro = 'Romanian', ron = 'Romanian', rum = 'Romanian', hu = 'Hungarian', hun = 'Hungarian', el = 'Greek', ell = 'Greek', gre = 'Greek', sv = 'Swedish', swe = 'Swedish', da = 'Danish', dan = 'Danish',
	no = 'Norwegian', nor = 'Norwegian', nb = 'Norwegian', nob = 'Norwegian', fi = 'Finnish', fin = 'Finnish', he = 'Hebrew', heb = 'Hebrew', fa = 'Persian', fas = 'Persian', per = 'Persian',
	ms = 'Malay', msa = 'Malay', may = 'Malay', vi = 'Vietnamese', vie = 'Vietnamese', th = 'Thai', tha = 'Thai', tl = 'Filipino', tgl = 'Filipino', fil = 'Filipino', si = 'Sinhala', sin = 'Sinhala',
	bg = 'Bulgarian', bul = 'Bulgarian', hr = 'Croatian', hrv = 'Croatian', sr = 'Serbian', srp = 'Serbian', sk = 'Slovak', slk = 'Slovak', slo = 'Slovak', sl = 'Slovenian', slv = 'Slovenian' }

local function track_rows(kind, property)
	local out = {}
	for i, t in ipairs(tracks(kind)) do
		local lang = t.lang and (LANG[t.lang:lower()] or t.lang)
		local name = lang or t.title or (kind == 'sub' and 'Subtitles ' or 'Audio ') .. i
		out[#out + 1] = { name, lang and t.title and t.title ~= t.lang and t.title or '', t.selected, function() mp.set_property_number(property, t.id) end }
	end
	return out
end

local lists = {
	quality = function()
		local list = tracks('video')
		table.sort(list, function(a, b) return (a['demux-h'] or 0) == (b['demux-h'] or 0) and (a['hls-bitrate'] or 0) > (b['hls-bitrate'] or 0) or (a['demux-h'] or 0) > (b['demux-h'] or 0) end)
		local out = {}
		for _, t in ipairs(list) do
			local rate = t['hls-bitrate'] and string.format('%.1f Mbit/s', t['hls-bitrate'] / 1e6) or ''
			out[#out + 1] = { t['demux-h'] and t['demux-h'] > 0 and t['demux-h'] .. 'p' or t.title or 'Video ' .. t.id, rate, t.selected, function() mp.set_property_number('vid', t.id) end }
		end
		return out
	end,
	speed = function()
		local out = {}
		for _, v in ipairs({ 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2 }) do
			out[#out + 1] = { v == 1 and 'Normal' or string.format('%g×', v), '', math.abs((prop['speed'] or 1) - v) < 0.01, function() mp.set_property_number('speed', v) end }
		end
		return out
	end,
	menu = function()
		local out = { { 'Speed', string.format('%g×', prop['speed'] or 1), false, 'speed' } }
		if #tracks('video') > 1 then out[#out + 1] = { 'Quality', '', false, 'quality' } end
		out[#out + 1] = { 'Audio language', '', false, 'audio' }
		out[#out + 1] = { 'Subtitles', '', false, 'subs' }
		for _, a in ipairs({ { 'servers', 'Servers', '' }, { 'cast', 'Cast to a TV', 'C' }, { 'download', 'Download', 'D' } }) do
			if state.can[a[1]] then out[#out + 1] = { a[2], a[3], false, app(a[1]) } end
		end
		if prop['duration'] and prop['duration'] > 0 then out[#out + 1] = { 'From the start', '', false, function() mp.command('seek 0 absolute') end } end
		out[#out + 1] = { 'More settings', '', false, 'settings' }
		return out
	end,
}

-- ---- subtitles: the film's own, the site's files, and those found online, with their size, place and timing ----

-- choice: what you picked, kept when the film goes on from another site: {off}, {name} or {online, at}
local subs = { files = {}, mine = nil, online = nil, looking = false, url = nil, choice = nil, asked = 0 }

local function sub_name(t)
	local label = t['external-filename'] and subs.files[t['external-filename']]
	local lang = t.lang and t.lang ~= 'und' and (LANG[t.lang:lower():gsub('[-_].*', '')] or t.lang)
	if label and label ~= '' then return label, 'From the site' end
	if t.external then return lang or 'Subtitles', 'From the site' end
	return lang or t.title, lang and t.title and t.title:lower() ~= lang:lower() and t.title ~= t.lang and t.title or ''
end

-- the film's and the site's subtitles; a second one of the same name gets a number
local function own_subs()
	local out, seen = {}, {}
	for i, t in ipairs(tracks('sub')) do
		if not (subs.url and t['external-filename'] == subs.url) then
			local name, note = sub_name(t)
			name = name or 'Subtitles ' .. i
			local key = name .. note
			seen[key] = (seen[key] or 0) + 1
			out[#out + 1] = { id = t.id, name = seen[key] > 1 and name .. ' ' .. seen[key] or name, note = note, on = t.selected }
		end
	end
	return out
end

local function drop_online()
	for _, t in ipairs(mp.get_property_native('track-list') or {}) do
		if t.type == 'sub' and subs.url and t['external-filename'] == subs.url then mp.commandv('sub-remove', t.id) end
	end
	subs.url = nil
end

-- a file found online; one that does not load makes way for the next of its language
local function online(lang, at, tries)
	subs.asked = subs.asked + 1
	local asked, url = subs.asked, lang.urls[at]
	subs.choice = { online = lang, at = at }
	subs.loading = lang.name
	mp.command_native_async({ 'sub-add', url, 'auto', lang.name }, function(ok)
		local there
		for _, t in ipairs(mp.get_property_native('track-list') or {}) do if t.type == 'sub' and t['external-filename'] == url then there = t.id end end
		if asked ~= subs.asked then   -- something else was picked meanwhile
			if there and url ~= subs.url then mp.commandv('sub-remove', there) end
			return
		end
		subs.loading = nil
		if ok and there then
			if subs.url ~= url then drop_online() end
			subs.url = url
			mp.set_property_number('sid', there)
			mp.set_property_bool('sub-visibility', true)
		elseif tries > 1 and lang.urls[at + 1] then return online(lang, at + 1, tries - 1)
		else
			subs.choice = nil
			say('These subtitles could not be loaded', 3)
		end
		redraw()
	end)
	redraw()
end

local function pick_sub(id, name)
	subs.asked, subs.loading = subs.asked + 1, nil
	subs.choice = id and { name = name } or { off = true }
	if id then mp.set_property_number('sid', id) else mp.set_property('sid', 'no') end
end

-- a stream began: what you had picked, else your language. mpv alone takes the first file of the site, in any language
local function start_subs()
	local c, own = subs.choice, own_subs()
	if c and c.off then return mp.set_property('sid', 'no') end
	if c and c.online then
		subs.url = nil   -- the file went with the stream before
		return online(c.online, c.at, 1)
	end
	local want = c and c.name or subs.mine
	if not want then return end
	local site_file
	for _, s in ipairs(own) do
		if s.name:lower():find(want:lower(), 1, true) then return mp.set_property_number('sid', s.id) end
		if s.on and s.note == 'From the site' and not s.name:find('^Subtitles') then site_file = true end
	end
	if site_file then mp.set_property('sid', 'no') end
end

local function look_online()
	if subs.online or subs.looking or not state.can.subs then return end
	subs.looking = true
	app('subtitles')()
	mp.add_timeout(20, function() if subs.looking then subs.looking, subs.online = false, {}; redraw() end end)
end

local function keep(name, value) mp.set_property_number(name, value); mp.commandv('script-message', 'anantplay', 'keep', name, tostring(value)) end

-- one language found online: a click takes its best file, and once it is on the next one
local function online_row(lang)
	local c = subs.choice
	local on = c and c.online and c.online.name == lang.name
	local n = #lang.urls
	local note = subs.loading == lang.name and 'Loading…' or on and n > 1 and c.at .. ' of ' .. n or n > 1 and n .. ' files' or ''
	return { lang.name, note, on and not subs.loading, function() if not on then online(lang, 1, 3) end end, keep = true }
end

lists.subs = function()
	local out, own = {}, own_subs()
	local any = false
	for _, t in ipairs(tracks('sub')) do any = any or t.selected end
	out[1] = { 'Off', '', not any and not subs.loading, function() pick_sub() end }
	for _, s in ipairs(own) do out[#out + 1] = { s.name, s.note, s.on, function() pick_sub(s.id, s.name) end } end
	if state.can.subs then
		out[#out + 1] = { 'Found online', head = true }
		if not subs.online then out[#out + 1] = { 'Looking for subtitles…', muted = true }
		elseif #subs.online == 0 then
			out[#out + 1] = { 'None for this title', muted = true }
			out[#out + 1] = { 'Look again', '', false, function() subs.online = nil; look_online() end, keep = true }
		else
			local c, shown = subs.choice and subs.choice.online and subs.choice, nil
			for _, l in ipairs(subs.online) do if l.name == subs.mine then shown = l; out[#out + 1] = online_row(l) end end
			if c and c.online ~= shown then out[#out + 1] = online_row(c.online) end
			if c and not subs.loading and #c.online.urls > 1 then
				out[#out + 1] = { 'Wrong text or timing? Try another', '', false, function() online(c.online, c.at % #c.online.urls + 1, 3) end, keep = true }
			end
			if #subs.online > 1 or not shown then out[#out + 1] = { shown and 'Other languages' or 'All languages', tostring(#subs.online), false, 'sublangs' } end
		end
	end
	if any then
		local size, place, delay = prop['sub-scale'] or 1, prop['sub-pos'] or 100, prop['sub-delay'] or 0
		out[#out + 1] = { 'How they look', head = true }
		out[#out + 1] = { 'Size', string.format('%d%%', size * 100 + 0.5), step = function(d) keep('sub-scale', math.max(0.5, math.min(2.5, size + d * 0.1))) end }
		out[#out + 1] = { 'Height', place >= 100 and 'Bottom' or string.format('+%d', 100 - place), step = function(d) keep('sub-pos', math.max(50, math.min(100, place - d * 5))) end }
		out[#out + 1] = { 'Timing', math.abs(delay) < 0.05 and 'In time' or string.format('%+.1f s', delay), step = function(d) mp.set_property_number('sub-delay', math.floor((delay + d * 0.1) * 10 + 0.5) / 10) end }
	end
	return out
end
lists.sublangs = function()
	local out = {}
	for _, l in ipairs(subs.online or {}) do out[#out + 1] = online_row(l); out[#out].back = true end
	return out
end

mp.register_script_message('ap-subs', function(json)
	local v = utils.parse_json(json or '') or {}
	subs.files, subs.mine = v.files or {}, v.mine ~= '' and v.mine or nil
	if subs.began then start_subs() end
	redraw()
end)
mp.register_script_message('ap-online', function(json)
	subs.online, subs.looking = utils.parse_json(json or '') or {}, false
	redraw()
end)

-- ---- the audio language ----

local LANGUAGES = { { 'en', 'English' }, { 'hi', 'Hindi' }, { 'ta', 'Tamil' }, { 'te', 'Telugu' }, { 'ml', 'Malayalam' }, { 'kn', 'Kannada' }, { 'bn', 'Bengali' }, { 'mr', 'Marathi' }, { 'gu', 'Gujarati' }, { 'pa', 'Punjabi' }, { 'ur', 'Urdu' },
	{ 'es', 'Spanish' }, { 'pt', 'Portuguese' }, { 'fr', 'French' }, { 'de', 'German' }, { 'it', 'Italian' }, { 'ru', 'Russian' }, { 'tr', 'Turkish' }, { 'ar', 'Arabic' },
	{ 'id', 'Indonesian' }, { 'ja', 'Japanese' }, { 'ko', 'Korean' }, { 'zh', 'Chinese' } }

local function language_name(code)
	for _, l in ipairs(LANGUAGES) do if l[1] == code then return l[2] end end
	return LANG[code] or code
end

-- this stream's track in the language: its tag decides, its title when it has none
local function language_track(code)
	local name = language_name(code)
	for _, t in ipairs(tracks('audio')) do
		local tag = (t.lang or ''):lower():gsub('[-_].*', '')
		if tag == '' or tag == 'und' then
			if (t.title or ''):lower():find(name:lower(), 1, true) then return t end
		elseif tag == code or LANG[tag] == name then return t end
	end
end

local function language(...) mp.commandv('script-message', 'anantplay', 'language', ...) end

-- the stream's own track when it has one; else the app looks on the site's other servers and on other sites (player.rs)
local function want_language(code)
	local t = language_track(code)
	state.language = code
	if t then
		mp.set_property_number('aid', t.id)
		say(language_name(code) .. ' audio is on', 2.5)
	end
	language(t and 'here' or 'want', code)
end

lists.audio = function()
	local out = track_rows('audio', 'aid')
	if state.hunting then out[#out + 1] = { 'Stop looking for ' .. language_name(state.hunting), '', false, function() language('stop') end } end
	if state.before then out[#out + 1] = { 'Back to ' .. state.before, '', false, function() language('back') end } end
	out[#out + 1] = { 'Other languages…', '', false, 'languages' }
	return out
end
lists.languages = function()
	local out = {}
	for _, l in ipairs(LANGUAGES) do out[#out + 1] = { l[2], '', state.language == l[1], function() want_language(l[1]) end } end
	return out
end

-- a stream began: the language that is set, also when its tracks carry only a name (mpv itself goes by their tags)
local function start_language()
	if not state.fresh or not state.language or #tracks('audio') == 0 then return end
	state.fresh = false
	local t = language_track(state.language)
	if not t then language('missing', state.language) elseif not t.selected then mp.set_property_number('aid', t.id) end
end

lists.settings = function()
	return {
		{ 'Picture size', '', false, 'shape' },
		{ 'Sound goes to', '', false, 'device' },
		{ 'Take a picture', '', false, function() mp.command('screenshot') end },
	}
end

-- ---- the picture's size: all of it, the screen filled, cut to a shape (Picture.java on Android) ----

local SHAPES = { { 'Fit to screen' }, { 'Fill' }, { '16:9', 16 / 9 }, { '4:3', 4 / 3 }, { '18:9', 2 }, { '21:9', 2.39 }, { 'Stretch' } }
local shape, zoom = 1, 1

local function picture()
	local v = mp.get_property_native('video-params') or {}
	local cut = SHAPES[shape][2]
	mp.set_property_bool('keepaspect', shape ~= 7)
	mp.set_property_number('panscan', shape == 2 and 1 or 0)
	mp.set_property_number('video-zoom', math.log(zoom) / math.log(2))
	local crop = ''
	if cut and v.w and v.h and v.w > 0 and v.h > 0 then
		local r = v.w * (v.par or 1) / v.h
		local w, h = r > cut and v.w * cut / r or v.w, r > cut and v.h or v.h * r / cut
		w, h = math.floor(w / 2) * 2, math.floor(h / 2) * 2
		crop = string.format('%dx%d+%d+%d', w, h, math.floor((v.w - w) / 2), math.floor((v.h - h) / 2))
	end
	mp.set_property('video-crop', crop)
end

local function set_shape(i)
	shape, zoom = i, 1
	picture()
	say(SHAPES[i][1], 1.5)
end

-- from a zoom (Ctrl and the wheel, or two fingers on a touchpad): first back to all of the picture
local function next_shape() set_shape(zoom > 1 and 1 or shape % #SHAPES + 1) end

-- it stops at stages: all of the picture, the screen filled, 150 %, 200 %, 300 %
local function zoom_step(dir)
	local v, fill = mp.get_property_native('video-params') or {}, 1
	if (v.aspect or 0) > 0 and W > 0 and H > 0 then fill = math.max(W / H / v.aspect, v.aspect / (W / H)) end
	local stages = { 1 }
	if fill >= 1.04 and fill < 3 then stages[2] = fill end
	for _, z in ipairs({ 1.5, 2, 3 }) do if math.abs(z / fill - 1) > 0.08 then stages[#stages + 1] = z end end
	table.sort(stages)
	local now = shape == 2 and fill or zoom
	local to = now
	for _, z in ipairs(stages) do
		if dir > 0 and z > now * 1.01 then to = z break end
		if dir < 0 and z < now * 0.99 then to = z end
	end
	shape, zoom = 1, to
	picture()
	say(to == 1 and SHAPES[1][1] or to == fill and SHAPES[2][1] or string.format('%d%%', to * 100 + 0.5), 1)
end
mp.add_key_binding('Ctrl+WHEEL_UP', 'zoom-in', function() zoom_step(1) end)
mp.add_key_binding('Ctrl+WHEEL_DOWN', 'zoom-out', function() zoom_step(-1) end)

lists.shape = function()
	local out = {}
	for i, v in ipairs(SHAPES) do out[i] = { v[1], '', zoom == 1 and shape == i, function() set_shape(i) end } end
	return out
end
lists.device = function()
	local out = {}
	for _, d in ipairs(mp.get_property_native('audio-device-list') or {}) do
		out[#out + 1] = { d.name == 'auto' and 'Automatic' or d.description, '', d.name == prop['audio-device'], function() mp.set_property('audio-device', d.name) end }
	end
	return out
end

-- a list opened from another one goes back to it
local TITLES = { subs = 'Subtitles', audio = 'Audio language', languages = 'Other languages', quality = 'Quality', speed = 'Speed', menu = 'More', settings = 'More settings', shape = 'Picture size',
	sublangs = 'Subtitles found online', device = 'Sound goes to' }
local function list_back()
	state.list, state.first = state.parents and table.remove(state.parents) or nil, 1
end

local function open(name) return function() state.list, state.parents = state.list ~= name and name or nil, {} end end

local function draw_list(bottom)
	if state.list == 'subs' then look_online() end
	local rows = lists[state.list]()
	local h, w = 38 * S, (state.list:find('^sub') and 330 or 250) * S
	local top = 44 * S   -- Back, and what the list is for
	local most = math.max(1, math.min(#rows, math.floor((bottom - 30 * S - top) / h)))
	state.first = math.max(1, math.min(state.first or 1, #rows - most + 1))
	local x1 = math.min(W - 16 * S, (state.list_x or W) + w / 2)
	local x0, y0 = x1 - w, bottom - most * h - 12 * S - top
	rect(x0, y0, x1, bottom, '1C1717', 0.97, 10 * S)
	spot('list', x0, y0, x1, bottom)
	if state.over == 'listback' then rect(x0 + 6 * S, y0 + 6 * S, x1 - 6 * S, y0 + top, 'FFFFFF', 0.1, 6 * S) end
	icon('arrow_back', x0 + 24 * S, y0 + 6 * S + (top - 6 * S) / 2, 20 * S)
	text(x0 + 42 * S, y0 + 6 * S + (top - 6 * S) / 2, TITLES[state.list] or 'Back', { size = 15 * S, colour = MUTED })
	spot('listback', x0 + 6 * S, y0 + 6 * S, x1 - 6 * S, y0 + top, nil, list_back)
	y0 = y0 + top
	if state.first + most <= #rows then icon('expand_more', x1 - 22 * S, bottom - 18 * S, 20 * S, MUTED) end   -- the wheel brings the rest
	local function draw_row(i, row)
		local id, y = 'row' .. i, y0 + 6 * S + (i - 1) * h
		if row.head then
			rect(x0 + 16 * S, y + 7 * S, x1 - 16 * S, y + 8 * S, 'FFFFFF', 0.12)
			text(x0 + 16 * S, y + h / 2 + 5 * S, row[1], { size = 13 * S, colour = MUTED, bold = true })
			return
		elseif row.muted then
			text(x0 + 42 * S, y + h / 2, row[1], { size = 15 * S, colour = MUTED })
			return
		elseif row.step then   -- a value between - and +
			text(x0 + 42 * S, y + h / 2, row[1], { size = 16 * S })
			for _, b in ipairs({ { 'less', 'remove', x1 - 126 * S, -1 }, { 'more', 'add', x1 - 26 * S, 1 } }) do
				local me = id .. b[1]
				rect(b[3] - 15 * S, y + h / 2 - 15 * S, b[3] + 15 * S, y + h / 2 + 15 * S, 'FFFFFF', state.over == me and 0.25 or 0.1, 15 * S)
				icon(b[2], b[3], y + h / 2, 18 * S)
				spot(me, b[3] - 19 * S, y, b[3] + 19 * S, y + h, nil, function() row.step(b[4]) end)
			end
			text(x1 - 76 * S, y + h / 2, row[2], { size = 15 * S, an = 5 })
			return
		end
		if state.over == id then rect(x0 + 6 * S, y, x1 - 6 * S, y + h, 'FFFFFF', 0.1, 6 * S) end
		if row[3] then icon('check', x0 + 24 * S, y + h / 2, 19 * S, ACCENT) end
		local more = type(row[4]) == 'string' and 16 * S or 0
		if more > 0 then icon('chevron_right', x1 - 20 * S, y + h / 2, 18 * S, MUTED) end
		local note = (#row[2] > 0 and (12 + 7 * #row[2]) * S or 0) + more
		text(x0 + 42 * S, y + h / 2, row[1], { size = 16 * S, bold = row[3], clip = { x0, y, x1 - 14 * S - math.min(note, w / 2), y + h } })
		text(x1 - 16 * S - more, y + h / 2, row[2], { size = 14 * S, an = 6, colour = MUTED, clip = { x0 + w / 2, y, x1, y + h } })
		spot(id, x0 + 6 * S, y, x1 - 6 * S, y + h, nil, function()
			if type(row[4]) == 'string' then state.parents = state.parents or {}; table.insert(state.parents, state.list); state.list, state.first = row[4], 1
			elseif row.back then list_back(); row[4]()
			elseif row.keep then row[4]()
			else state.list = nil; row[4]() end
		end)
	end
	for i = 1, most do draw_row(i, rows[state.first + i - 1]) end
end

local function quality()
	local h = prop['height']
	if not h or h == 0 then return '' end
	return h >= 2000 and '4K' or (math.floor(h + 0.5) .. 'p')
end

local BAR = 74   -- height of the bar without its fade

local function is_live() return not prop['duration'] or prop['duration'] <= 0 or prop['seekable'] == false end

local function seek_bar(y)
	if is_live() then return end
	local dur, pos = prop['duration'], state.drag or prop['time-pos'] or 0
	local x0, x1 = 14 * S, W - 14 * S
	local at = function(t) return x0 + (x1 - x0) * math.max(0, math.min(1, t / dur)) end
	local hot = state.over == 'seek' or state.drag
	local th = (hot and 2.5 or 1.5) * S
	rect(x0, y - th, x1, y + th, 'FFFFFF', 0.24)
	for _, r in ipairs((prop['demuxer-cache-state'] or {})['seekable-ranges'] or {}) do   -- what is already here
		if r['end'] > r['start'] then rect(at(r['start']), y - th, at(r['end']), y + th, 'FFFFFF', 0.32) end
	end
	if at(pos) > x0 + 1 then rect(x0, y - th, at(pos), y + th, ACCENT, 1) end
	local k = (hot and 7.5 or 5.5) * S
	rect(at(pos) - k, y - k, at(pos) + k, y + k, ACCENT, 1, k)
	spot('seek', x0 - 6 * S, y - 11 * S, x1 + 6 * S, y + 9 * S)
	state.seek = { x0 = x0, x1 = x1, dur = dur }
	if hot then
		local x = math.max(x0, math.min(x1, state.mx))
		local tx = math.max(x0 + 30 * S, math.min(x1 - 30 * S, x))
		rect(tx - 32 * S, y - 42 * S, tx + 32 * S, y - 16 * S, '1C1717', 0.94, 5 * S)
		text(tx, y - 29 * S, clock(dur * (x - x0) / (x1 - x0)), { size = 15 * S, an = 5, bold = true })
	end
end

-- the slider slides out while the mouse is there; returns where the next thing goes
local function volume(x, y)
	local v, muted = prop['volume'] or 100, prop['mute']
	local wide = state.over == 'mute' or state.over == 'volume' or state.drag_what == 'volume'
	button('mute', (muted or v == 0) and 'volume_off' or v < 50 and 'volume_down' or 'volume_up', x, y, not wide and 'Volume' or nil, function() mp.command('cycle mute') end)
	if not wide then return x + 30 * S end
	local x0, x1 = x + 26 * S, x + 92 * S
	local at = x0 + (x1 - x0) * math.min(1, (muted and 0 or v) / 100)
	rect(x0, y - 1.5 * S, x1, y + 1.5 * S, 'FFFFFF', 0.3)
	if at > x0 + 1 then rect(x0, y - 1.5 * S, at, y + 1.5 * S, TEXT, 1) end
	rect(at - 6 * S, y - 6 * S, at + 6 * S, y + 6 * S, TEXT, 1, 6 * S)
	spot('volume', x0 - 8 * S, y - 18 * S, x1 + 8 * S, y + 18 * S, string.format('Volume %d%%', v))
	state.vol = { x0 = x0, x1 = x1 }
	return x1 + 20 * S
end

local lock

local function buttons(y)
	-- the left: previous, play, next, the volume, the time
	local x, step = 36 * S, 46 * S
	if state.can.prev then button('prev', 'skip_previous', x, y, 'Previous episode (B)', app('prev'), 28); x = x + step end
	button('play', prop['pause'] and 'play_arrow' or 'pause', x, y, prop['pause'] and 'Play (Space)' or 'Pause (Space)', function() mp.command('cycle pause') end, 34)
	x = x + step
	if state.can.next then button('next', 'skip_next', x, y, 'Next episode (N)', app('next'), 28); x = x + step end
	x = volume(x, y)
	if is_live() then
		rect(x, y - 4 * S, x + 8 * S, y + 4 * S, ACCENT, 1, 4 * S)
		text(x + 15 * S, y, 'LIVE', { size = 15 * S, bold = true })
		x = x + 70 * S
	else
		local now = state.drag or prop['time-pos'] or 0
		local t = (state.left and '-' .. clock(prop['duration'] - now) or clock(now)) .. ' / ' .. clock(prop['duration'])
		local w = 8 * #t * S
		text(x, y, t, { size = 15.5 * S })
		spot('time', x - 4 * S, y - 16 * S, x + w, y + 16 * S, nil, function() state.left = not state.left end)   -- how much is left, or how far it is
		x = x + w + 10 * S
	end

	-- the right: on a narrow window the least used ones go, they are in the settings too
	local list = { { 'full', prop['fullscreen'] and 'fullscreen_exit' or 'fullscreen', prop['fullscreen'] and 'Exit full screen (F)' or 'Full screen (F)', function() mp.command('cycle fullscreen') end, 30 },
		{ 'size', 'fit_screen', 'Picture size: ' .. (zoom > 1 and string.format('%d%%', zoom * 100 + 0.5) or SHAPES[shape][1]), next_shape },
		{ 'lock', 'lock_open', 'Lock the controls', function() lock(true) end, 22 },
		{ 'menu', 'settings', 'Settings', open('menu') } }
	local add = function(when, ...) if when then list[#list + 1] = { ... } end end
	add(true, 'subs', 'closed_caption', 'Subtitles', open('subs'))
	add(#tracks('audio') > 1 or state.can.language, 'audio', 'language', 'Audio language', open('audio'))
	add(state.can.cast, 'cast', 'cast', 'Cast to a TV (C)', app('cast'))
	add(state.can.servers, 'servers', 'dns', 'Servers: back to the site page', app('servers'))
	add(state.can.download, 'download', 'download', 'Download (D)', app('download'))
	local rx = W - 36 * S
	local fit = math.max(4, math.floor((rx - x) / (44 * S)) + 1)
	for i = 1, math.min(#list, fit) do
		button(list[i][1], list[i][2], rx, y, list[i][3], list[i][4], list[i][5])
		if list[i][1] == state.list then state.list_x = rx end
		if list[i][1] == 'menu' and quality() == '4K' then   -- YouTube's small mark on the gear
			rect(rx + 4 * S, y - 15 * S, rx + 22 * S, y - 4 * S, ACCENT, 1, 2 * S)
			text(rx + 13 * S, y - 9.5 * S, '4K', { size = 10 * S, an = 5, bold = true })
		end
		rx = rx - 44 * S
	end
end

-- the top left: Back, and what plays
local function heading()
	button('leave', 'arrow_back', 40 * S, 38 * S, "Back to Let's Play", function() mp.command('quit') end, 26)
	local line = {}
	for _, s in ipairs({ state.line, quality() }) do if s ~= '' then line[#line + 1] = s end end
	if prop['speed'] and prop['speed'] ~= 1 then line[#line + 1] = string.format('%g×', prop['speed']) end
	local clip, x = { 0, 0, W - 24 * S, 90 * S }, 72 * S
	text(x, (#line > 0 and 28 or 38) * S, state.title ~= '' and state.title or prop['media-title'] or '', { size = 21 * S, bold = true, clip = clip })
	if #line > 0 then text(x, 50 * S, table.concat(line, '  ·  '), { size = 15 * S, colour = 'DDD8D8', clip = clip }) end
end

-- the sign YouTube shows for a moment in the middle when the film is paused or goes on
local function bezel()
	if not state.bezel then return end
	rect(W / 2 - 36 * S, H / 2 - 36 * S, W / 2 + 36 * S, H / 2 + 36 * S, '000000', 0.5, 36 * S)
	icon(state.bezel, W / 2, H / 2, 46 * S)
end

-- ---- the lock: no controls, and no key or click does anything until it is opened ----

local function unlock_pill()
	if not state.pill then return end
	local label = 'Locked. Click here to unlock'
	local w, h = 272 * S, 46 * S
	local x0, y0 = W / 2 - w / 2, H - 110 * S
	rect(x0, y0, x0 + w, y0 + h, TEXT, 0.95, h / 2)
	icon('lock', x0 + 28 * S, y0 + h / 2, 22 * S, DARK)
	text(x0 + 48 * S, y0 + h / 2, label, { size = 16 * S, bold = true, colour = DARK })
	spot('unlock', x0, y0, x0 + w, y0 + h)
end

local function skip_offer(bottom)
	if not state.skip then return end
	local label = 'Skip ' .. state.skip.kind
	local w, h = (56 + 7.6 * #label) * S, 42 * S
	local x1, y1 = W - 24 * S, bottom - 14 * S
	rect(x1 - w, y1 - h, x1, y1, state.over == 'skip' and '3A3030' or '1C1717', 0.94, 10 * S)
	icon('skip_next', x1 - w + 24 * S, y1 - h / 2, 24 * S)
	text(x1 - w + 42 * S, y1 - h / 2, label, { size = 17 * S, bold = true })
	spot('skip', x1 - w, y1 - h, x1, y1, nil, function() mp.commandv('seek', state.skip.to, 'absolute') end)
end

local function render()
	spots = {}
	ass = assdraw.ass_new()
	if W <= 0 or H <= 0 then
		overlay:remove()
		mp.disable_key_bindings('ap_bar')
		return
	end
	if state.locked then
		unlock_pill()
		search_pill()
		draw_rings()
		overlay.res_x, overlay.res_y, overlay.data = W, H, ass.text
		overlay:update()
		mp.disable_key_bindings('ap_bar')
		return
	end
	bezel()
	search_pill()
	draw_note()
	draw_rings()
	if state.shown then
		for i = 0, 23 do   -- ASS has no gradients: thin strips, each a little darker
			local y, h = H - (BAR + 90) * S + i * (BAR + 90) / 24 * S, (BAR + 90) / 24 * S
			rect(0, y, W, y + h, '000000', 0.72 * ((i + 1) / 24) ^ 1.3)
			rect(0, i * 110 / 24 * S, W, (i + 1) * 110 / 24 * S, '000000', 0.62 * (1 - i / 24) ^ 1.3)
		end
		seek_bar(H - 58 * S)
		buttons(H - 29 * S)
		heading()
	end
	if state.shown and state.list then draw_list(H - BAR * S) else skip_offer(state.shown and H - (BAR - 4) * S or H) end
	for _, s in ipairs(spots) do
		if s.id == state.over and s.tip and not state.list then
			local w = (18 + 7.6 * #s.tip) * S
			local x = math.max(w / 2 + 8 * S, math.min(W - w / 2 - 8 * S, (s.x0 + s.x1) / 2))
			local y = s.y0 > 60 * S and s.y0 - 18 * S or s.y1 + 18 * S
			rect(x - w / 2, y - 13 * S, x + w / 2, y + 13 * S, '1C1717', 0.97, 6 * S)
			text(x, y, s.tip, { size = 14 * S, an = 5 })
		end
	end
	overlay.res_x, overlay.res_y, overlay.data = W, H, ass.text
	overlay:update()
	-- clicks belong to the bar only where it is; everywhere else they stay mpv's
	local x0, y0, x1, y1 = W, H, 0, 0
	local apart = { leave = true, stop = true }   -- far from the bar: the film between them stays mpv's
	for _, s in ipairs(spots) do if not apart[s.id] then x0, y0, x1, y1 = math.min(x0, s.x0), math.min(y0, s.y0), math.max(x1, s.x1), math.max(y1, s.y1) end end
	if apart[state.over] then for _, s in ipairs(spots) do if s.id == state.over then x0, y0, x1, y1 = s.x0, s.y0, s.x1, s.y1 end end end
	if x1 > x0 then
		mp.set_mouse_area(math.floor(x0), math.floor(y0), math.ceil(x1), math.ceil(y1), 'ap_bar')
		mp.enable_key_bindings('ap_bar', 'allow-hide-cursor')
	else
		mp.disable_key_bindings('ap_bar')
	end
end

-- drawn at most 30 times a second, and only when something changed
local due = false
redraw = function()
	if due then return end
	due = true
	mp.add_timeout(0.033, function() due = false; render() end)
end

-- ---- showing and hiding ----

local hider
local function show(seconds)
	if state.locked then return end
	state.shown = true
	state.until_ = mp.get_time() + (seconds or HIDE_AFTER)
	if not hider then
		hider = mp.add_periodic_timer(0.25, function()
			local on_bar = state.over and state.over ~= 'skip' and state.over ~= 'stop'
			if mp.get_time() < state.until_ or prop['pause'] or state.drag or on_bar or state.list then return end
			hider:kill()
			hider = nil
			state.shown = false
			redraw()
		end)
	end
	redraw()
end

local pill_timer
local function show_pill()
	state.pill = true
	if pill_timer then pill_timer:kill() end
	pill_timer = mp.add_timeout(3, function() state.pill = false; redraw() end)
	redraw()
end

-- an exclusive section: mpv looks at no other key while it is on. The window's own close button still works, and so does the sound
mp.commandv('define-section', 'ap_lock', table.concat({ 'MBTN_LEFT script-message ap-locked click', 'ESC script-message ap-locked', 'SPACE script-message ap-locked', 'MBTN_BACK script-message ap-locked', 'BS script-message ap-locked',
	'CLOSE_WIN quit', 'VOLUME_UP add volume 5', 'VOLUME_DOWN add volume -5', 'MUTE cycle mute', 'PLAYPAUSE cycle pause', 'PLAY set pause no', 'PAUSE set pause yes' }, '\n'), 'force')
lock = function(on)
	state.locked, state.list, state.shown, state.pill = on, nil, false, false
	if on then mp.commandv('enable-section', 'ap_lock', 'exclusive'); show_pill() else mp.commandv('disable-section', 'ap_lock') end
	redraw()
end

-- ---- the mouse ----

local function find()
	for i = #spots, 1, -1 do
		local s = spots[i]
		if state.mx >= s.x0 and state.mx <= s.x1 and state.my >= s.y0 and state.my <= s.y1 then return s end
	end
end

local function slide()
	if state.drag_what == 'seek' then
		state.drag = state.seek.dur * math.max(0, math.min(1, (state.mx - state.seek.x0) / (state.seek.x1 - state.seek.x0)))
	elseif state.drag_what == 'volume' then
		mp.set_property_bool('mute', false)
		mp.set_property_number('volume', math.floor(100 * math.max(0, math.min(1, (state.mx - state.vol.x0) / (state.vol.x1 - state.vol.x0)))))
	end
end

mp.register_script_message('ap-locked', function(click)
	local s = click and state.pill and find()
	if s and s.id == 'unlock' then state.over = nil; lock(false); show() else show_pill() end
end)

mp.observe_property('mouse-pos', 'native', function(_, m)
	if not m then return end
	if state.locked then
		if m.x ~= state.mx or m.y ~= state.my then state.mx, state.my = m.x, m.y; show_pill() end
		return
	end
	if not m.hover then
		state.over = nil
		state.until_ = math.min(state.until_, mp.get_time() + 0.4)
		return redraw()
	end
	if m.x == state.mx and m.y == state.my then return end
	state.mx, state.my = m.x, m.y
	local s = find()
	state.over = s and s.id or nil
	slide()
	show()
end)

local pressed
mp.set_key_bindings({ { 'mbtn_left', function()
	local s = pressed
	pressed = nil
	if state.drag_what then
		if state.drag_what == 'seek' and state.drag then mp.commandv('seek', state.drag, 'absolute') end
		state.drag, state.drag_what = nil, nil
	elseif s and find() and find().id == s.id and s.act then
		if s.id ~= state.list and s.id ~= 'listback' and not s.id:find('^row') and not lists[s.id] then state.list = nil end
		if lists[s.id] then state.first = 1 end
		s.act()
	end
	show()
end, function()
	pressed = find()
	if pressed and (pressed.id == 'seek' or pressed.id == 'volume') then
		state.drag_what = pressed.id
		slide()
	end
	show()
end }, { 'mbtn_left_dbl', 'ignore' },
	{ 'wheel_up', function() if state.list then state.first = (state.first or 1) - 1; redraw() else mp.command('add volume 5') end end },
	{ 'wheel_down', function() if state.list then state.first = (state.first or 1) + 1; redraw() else mp.command('add volume -5') end end } }, 'ap_bar', 'force')

-- a click on the picture pauses, two make it full screen
local click
mp.add_key_binding('MBTN_LEFT', 'click', function(e)
	if e.event ~= 'up' or e.canceled or state.locked then return end
	if state.list then
		state.list = nil
		return redraw()
	end
	if click then
		click:kill()
		click = nil
		return
	end
	click = mp.add_timeout(0.25, function() click = nil; mp.command('cycle pause') end)
end, { complex = true })

-- ---- what it shows ----

for name, kind in pairs({ ['time-pos'] = 'number', duration = 'number', pause = 'bool', fullscreen = 'bool', volume = 'number', mute = 'bool', speed = 'number', height = 'number',
	seekable = 'bool', ['paused-for-cache'] = 'bool', ['media-title'] = 'string', ['sub-scale'] = 'number', ['sub-delay'] = 'number', ['sub-pos'] = 'number', ['video-aspect-override'] = 'number', ['audio-device'] = 'string', ['track-list'] = 'native', ['demuxer-cache-state'] = 'native' }) do
	mp.observe_property(name, kind, function(_, v)
		local old = prop[name]
		prop[name] = v
		if name == 'pause' and old ~= nil and old ~= v and not state.locked then
			state.bezel = v and 'pause' or 'play_arrow'
			mp.add_timeout(0.5, function() state.bezel = nil; redraw() end)
			show()
		elseif name == 'volume' and old ~= nil and old ~= v then show()
		end
		if name == 'track-list' then start_language() end
		if name == 'paused-for-cache' and old ~= v then draw_rings() end
		if state.shown and (name ~= 'time-pos' or math.floor(old or -1) ~= math.floor(v or -1)) then redraw() end
	end)
end

mp.observe_property('osd-dimensions', 'native', function(_, d)
	if not d then return end
	W, H = d.w, d.h
	S = math.max(0.7, math.min(2.5, (mp.get_property_number('display-hidpi-scale', 1) or 1) * (H > 1300 and 1.25 or 1)))
	draw_rings()
	redraw()
end)

mp.register_event('seek', function() show(1.5) end)
mp.register_event('start-file', function() state.fresh, subs.began, state.starting = true, false, true; draw_rings() end)
mp.register_event('end-file', function() state.starting = true; draw_rings() end)   -- another stream is looked for
-- the first picture is on the screen, or the one after a jump
mp.register_event('playback-restart', function() state.starting = false; draw_rings() end)
mp.register_event('file-loaded', function()
	show(4)
	start_language()
	subs.began = true
	start_subs()
	if shape ~= 1 or zoom ~= 1 then picture() end   -- another stream may have another size
end)

mp.register_script_message('ap-info', function(title, line)
	state.title, state.line = title or '', line or ''
	redraw()
end)
mp.register_script_message('ap-can', function(names)
	state.can = {}
	for n in (names or ''):gmatch('%S+') do state.can[n] = true end
	redraw()
end)
mp.register_script_message('ap-language', function(set, hunting, before)
	local some = function(s) return s and s ~= '' and s or nil end
	state.language, state.hunting, state.before = some(set), some(hunting), some(before)
	start_language()
	redraw()
end)
mp.register_script_message('ap-search', function(json)
	local old, new = state.search, utils.parse_json(json or '')
	state.search = type(new) == 'table' and new or nil
	if old and state.search then state.search.x, state.search.y = old.x, old.y end
	redraw()
end)
mp.register_script_message('ap-skip', function(kind, to)
	state.skip = kind and tonumber(to) and { kind = kind, to = tonumber(to) } or nil
	redraw()
end)
-- Esc: the open list goes first, then full screen, then the player
mp.add_key_binding(nil, 'esc', function()
	if state.list then list_back(); redraw() elseif prop['fullscreen'] then mp.set_property_bool('fullscreen', false) else mp.command('quit') end
end)
mp.add_key_binding('t', 'subs', function()
	if state.locked then return end
	open('subs')()
	state.first, state.list_x = 1, nil
	show()
end)
mp.add_key_binding('s', 'skip', function() if state.skip then mp.commandv('seek', state.skip.to, 'absolute') end end)
