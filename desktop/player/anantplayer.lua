-- The controls of AnantPlayer on Windows, laid out like the Windows media player: one bar along the bottom with the
-- seek bar over its whole width, then the title on the left, the transport buttons in the middle and everything else on
-- the right. (The Android player has the same bar: PlayerActivity.fitChips.) Its buttons open small lists above them.
-- uosc still brings the icons; its own timeline and controls are off in uosc.conf.
--
-- The app (desktop/app/src/player.rs) talks to it with script messages:
--   ap-info <title> <line>     what plays, and the smaller line under it (episode, site)
--   ap-skip <kind> <seconds>   offer to skip an intro; without arguments the offer goes
--   ap-language <set> <looking> <from>   the audio language set, the one looked for, the site the film came from
--   ap-can <names>             the app's buttons that make sense for this video: "prev next servers download cast"
-- and the buttons answer with `script-message anantplay <action>`.

local mp = require 'mp'
local assdraw = require 'mp.assdraw'

-- colours as ASS wants them: BBGGRR
local ACCENT, TEXT, MUTED, DARK = '5C3BFF', 'F7F5F5', 'ABA1A1', '0E0B0B'
local HIDE_AFTER = 2.5
local FONT = mp.get_property('platform') == 'windows' and 'Segoe UI' or 'sans-serif'

local overlay = mp.create_osd_overlay('ass-events')
local state = { title = '', line = '', skip = nil, can = {}, shown = false, until_ = 0, mx = -1, my = -1, over = nil, drag = nil, menu = false, list = nil }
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

-- ---- the small lists: {name, note, on, act} per row ----

local LANG = { en = 'English', eng = 'English', hi = 'Hindi', hin = 'Hindi', es = 'Spanish', spa = 'Spanish', fr = 'French', fre = 'French', fra = 'French', de = 'German', ger = 'German', deu = 'German',
	pt = 'Portuguese', por = 'Portuguese', it = 'Italian', ita = 'Italian', ja = 'Japanese', jpn = 'Japanese', ko = 'Korean', kor = 'Korean', zh = 'Chinese', chi = 'Chinese', zho = 'Chinese',
	ar = 'Arabic', ara = 'Arabic', ru = 'Russian', rus = 'Russian', ta = 'Tamil', tam = 'Tamil', te = 'Telugu', tel = 'Telugu', id = 'Indonesian', ind = 'Indonesian', tr = 'Turkish', tur = 'Turkish' }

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
	subs = function()
		local out = track_rows('sub', 'sid')
		local on = false
		for _, row in ipairs(out) do on = on or row[3] end
		table.insert(out, 1, { 'Off', '', not on, function() mp.set_property('sid', 'no') end })
		out[#out + 1] = { 'Find subtitles', 'T', false, app('subtitles') }
		return out
	end,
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

-- ---- the audio language ----

local LANGUAGES = { { 'en', 'English' }, { 'hi', 'Hindi' }, { 'ta', 'Tamil' }, { 'te', 'Telugu' }, { 'ml', 'Malayalam' }, { 'kn', 'Kannada' }, { 'bn', 'Bengali' }, { 'mr', 'Marathi' },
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
		mp.osd_message(language_name(code) .. ' audio is on', 2.5)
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
		{ 'Picture shape', '', false, 'shape' },
		{ 'Subtitle size', string.format('%d%%', (prop['sub-scale'] or 1) * 100 + 0.5), false, 'subsize' },
		{ 'Subtitle timing', string.format('%+.1f s', prop['sub-delay'] or 0), false, 'subdelay' },
		{ 'Sound goes to', '', false, 'device' },
		{ 'Take a picture', '', false, function() mp.command('screenshot') end },
	}
end
lists.shape = function()
	local out, now = {}, prop['video-aspect-override'] or -1
	for _, v in ipairs({ { 'As it is', -1 }, { '16:9', 16 / 9 }, { '4:3', 4 / 3 }, { '21:9', 21 / 9 } }) do
		out[#out + 1] = { v[1], '', math.abs(now - v[2]) < 0.02 or v[2] < 0 and now <= 0, function() mp.set_property_number('video-aspect-override', v[2]) end }
	end
	return out
end
lists.subsize = function()
	local out = {}
	for _, v in ipairs({ 0.6, 0.8, 1, 1.25, 1.5, 2 }) do out[#out + 1] = { string.format('%d%%', v * 100), '', math.abs((prop['sub-scale'] or 1) - v) < 0.01, function() mp.set_property_number('sub-scale', v) end } end
	return out
end
lists.subdelay = function()
	local out, now = {}, prop['sub-delay'] or 0
	for _, v in ipairs({ -0.5, -0.1, 0.1, 0.5 }) do
		out[#out + 1] = { string.format('%.1f s %s', math.abs(v), v < 0 and 'earlier' or 'later'), '', false, function() mp.set_property_number('sub-delay', now + v); state.list = 'subdelay' end }
	end
	out[#out + 1] = { 'In time with the file', '', math.abs(now) < 0.01, function() mp.set_property_number('sub-delay', 0) end }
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
local TITLES = { subs = 'Subtitles', audio = 'Audio language', languages = 'Other languages', quality = 'Quality', speed = 'Speed', menu = 'More', settings = 'More settings', shape = 'Picture shape',
	subsize = 'Subtitle size', subdelay = 'Subtitle timing', device = 'Sound goes to' }
local function list_back()
	state.list, state.first = state.parents and table.remove(state.parents) or nil, 1
end

local function open(name) return function() state.list, state.parents = state.list ~= name and name or nil, {} end end

local function draw_list(bottom)
	local rows = lists[state.list]()
	local h, w = 38 * S, 250 * S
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
	for i = 1, most do
		local row = rows[state.first + i - 1]
		local id, y = 'row' .. i, y0 + 6 * S + (i - 1) * h
		if state.over == id then rect(x0 + 6 * S, y, x1 - 6 * S, y + h, 'FFFFFF', 0.1, 6 * S) end
		if row[3] then icon('check', x0 + 24 * S, y + h / 2, 19 * S, ACCENT) end
		local note = #row[2] > 0 and (12 + 7 * #row[2]) * S or 0
		text(x0 + 42 * S, y + h / 2, row[1], { size = 16 * S, bold = row[3], clip = { x0, y, x1 - 14 * S - math.min(note, w / 2), y + h } })
		text(x1 - 16 * S, y + h / 2, row[2], { size = 14 * S, an = 6, colour = MUTED, clip = { x0 + w / 2, y, x1, y + h } })
		spot(id, x0 + 6 * S, y, x1 - 6 * S, y + h, nil, function()
			if type(row[4]) == 'string' then state.parents = state.parents or {}; table.insert(state.parents, state.list); state.list, state.first = row[4], 1 else state.list = nil; row[4]() end
		end)
	end
end

local function quality()
	local h = prop['height']
	if not h or h == 0 then return '' end
	return h >= 2000 and '4K' or (math.floor(h + 0.5) .. 'p')
end

local BAR = 104   -- height of the bar without its fade

local function seek_bar(y)
	local dur, pos = prop['duration'], state.drag or prop['time-pos'] or 0
	local pad, tw = 24 * S, 58 * S
	if not dur or dur <= 0 or prop['seekable'] == false then   -- live
		rect(pad, y - 4 * S, pad + 8 * S, y + 4 * S, ACCENT, 1, 4 * S)
		text(pad + 16 * S, y, 'LIVE', { size = 15 * S, bold = true })
		return
	end
	if dur >= 3600 then tw = 74 * S end
	local x0, x1 = pad + tw, W - pad - tw
	local at = function(t) return x0 + (x1 - x0) * math.max(0, math.min(1, t / dur)) end
	local hot = state.over == 'seek' or state.drag
	local th = (hot and 3 or 2) * S
	text(pad, y, clock(pos), { size = 15 * S })
	text(W - pad, y, clock(dur), { size = 15 * S, an = 6, colour = MUTED })
	rect(x0, y - th, x1, y + th, 'FFFFFF', 0.24, th)
	for _, r in ipairs((prop['demuxer-cache-state'] or {})['seekable-ranges'] or {}) do   -- what is already here
		if r['end'] > r['start'] then rect(at(r['start']), y - th, at(r['end']), y + th, 'FFFFFF', 0.3, th) end
	end
	if at(pos) > x0 + 1 then rect(x0, y - th, at(pos), y + th, ACCENT, 1, th) end
	local k = (hot and 8 or 6) * S
	rect(at(pos) - k, y - k, at(pos) + k, y + k, hot and TEXT or ACCENT, 1, k)
	spot('seek', x0 - 6 * S, y - 13 * S, x1 + 6 * S, y + 13 * S)
	state.seek = { x0 = x0, x1 = x1, dur = dur }
	if hot then
		local t = dur * math.max(0, math.min(1, (state.mx - x0) / (x1 - x0)))
		local x = math.max(x0, math.min(x1, state.mx))
		rect(x - 34 * S, y - 46 * S, x + 34 * S, y - 20 * S, '1C1717', 0.96, 6 * S)
		text(x, y - 33 * S, clock(t), { size = 15 * S, an = 5 })
	end
end

local function volume(x, y)
	local v, muted = prop['volume'] or 100, prop['mute']
	button('mute', (muted or v == 0) and 'volume_off' or v < 50 and 'volume_down' or 'volume_up', x, y, muted and 'Unmute (M)' or 'Mute (M)', function() mp.command('cycle mute') end)
	local x0, x1 = x + 24 * S, x + 104 * S
	local at = x0 + (x1 - x0) * math.min(1, (muted and 0 or v) / 100)
	rect(x0, y - 2 * S, x1, y + 2 * S, 'FFFFFF', 0.24, 2 * S)
	if at > x0 + 1 then rect(x0, y - 2 * S, at, y + 2 * S, TEXT, 1, 2 * S) end
	rect(at - 5 * S, y - 5 * S, at + 5 * S, y + 5 * S, TEXT, 1, 5 * S)
	spot('volume', x0 - 6 * S, y - 14 * S, x1 + 6 * S, y + 14 * S, string.format('Volume %d%%', v))
	state.vol = { x0 = x0, x1 = x1 }
end

local function buttons(y)
	local mid, live = W / 2, not prop['duration'] or prop['duration'] <= 0
	local gap = 46 * S
	-- the middle: previous, -10 s, play, +10 s, next; play stays where it is whatever the others do
	local r = 23 * S
	rect(mid - r, y - r, mid + r, y + r, ACCENT, 1, r)
	if state.over == 'play' then rect(mid - r, y - r, mid + r, y + r, 'FFFFFF', 0.14, r) end
	icon(prop['pause'] and 'play_arrow' or 'pause', mid, y, 30 * S)
	spot('play', mid - r, y - r, mid + r, y + r, prop['pause'] and 'Play (Space)' or 'Pause (Space)', function() mp.command('cycle pause') end)
	local edge = mid + 50 * S
	if not live then
		button('back', 'replay_10', mid - 50 * S, y, 'Back 10 s', function() mp.command('seek -10') end)
		button('forward', 'forward_10', mid + 50 * S, y, 'Forward 10 s', function() mp.command('seek 10') end)
	end
	if state.can.prev then button('prev', 'skip_previous', mid - 50 * S - gap, y, 'Previous episode (B)', app('prev')) end
	if state.can.next then button('next', 'skip_next', mid + 50 * S + gap, y, 'Next episode (N)', app('next')) end
	if state.can.prev or state.can.next then edge = edge + gap end

	-- the right: how it plays. On a narrow window the least used ones go, they are in the menu too
	local list = { { 'full', prop['fullscreen'] and 'fullscreen_exit' or 'fullscreen', prop['fullscreen'] and 'Exit full screen (F)' or 'Full screen (F)', function() mp.command('cycle fullscreen') end },
		{ 'menu', 'more_horiz', 'More', open('menu') } }
	local add = function(when, ...) if when then list[#list + 1] = { ... } end end
	add(true, 'subs', 'closed_caption', 'Subtitles', open('subs'))
	add(#tracks('video') > 1, 'quality', 'high_quality', 'Quality', open('quality'))
	add(#tracks('audio') > 1 or state.can.language, 'audio', 'language', 'Audio language', open('audio'))
	add(state.can.servers, 'servers', 'dns', 'Servers: back to the site page', app('servers'))
	add(state.can.cast, 'cast', 'cast', 'Cast to a TV (C)', app('cast'))
	add(state.can.download, 'download', 'download', 'Download (D)', app('download'))
	local x = W - 24 * S - 16 * S
	local vol = 150 * S
	local room = W / 2 - 24 * S - (edge - mid) - 34 * S - vol
	local fit = math.max(2, math.floor(room / (42 * S)))
	for i = 1, math.min(#list, fit) do
		button(list[i][1], list[i][2], x, y, list[i][3], list[i][4])
		if list[i][1] == state.list then state.list_x = x end
		x = x - 42 * S
	end
	volume(x - 92 * S, y)

	-- the left: what plays
	local x0, x1 = 24 * S, mid - (edge - mid) - 34 * S
	if x1 - x0 < 60 * S then return end
	local clip = { x0, y - 30 * S, x1, y + 30 * S }
	local line = {}
	for _, s in ipairs({ state.line, quality() }) do if s ~= '' then line[#line + 1] = s end end
	if prop['speed'] and prop['speed'] ~= 1 then line[#line + 1] = string.format('%g×', prop['speed']) end
	local two = #line > 0
	text(x0, two and y - 10 * S or y, state.title ~= '' and state.title or prop['media-title'] or '', { size = 19 * S, bold = true, clip = clip })
	if two then text(x0, y + 12 * S, table.concat(line, '  ·  '), { size = 14.5 * S, colour = MUTED, clip = clip }) end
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
	if W <= 0 or H <= 0 or state.menu then
		overlay:remove()
		mp.disable_key_bindings('ap_bar')
		return
	end
	if state.shown then
		local fade = 70
		for i = 0, 34 do   -- ASS has no gradients: thin strips, each a little darker
			local y = H - (BAR + fade) * S + i * fade / 35 * S
			rect(0, y, W, y + fade / 35 * S, DARK, 0.86 * ((i + 1) / 36) ^ 1.4)
		end
		rect(0, H - BAR * S, W, H, DARK, 0.86)
		seek_bar(H - 82 * S)
		buttons(H - 38 * S)
		button('leave', 'arrow_back', 40 * S, 36 * S, 'Back to AnantPlay', function() mp.command('quit') end, 26)
	end
	if state.shown and state.list then draw_list(H - (BAR + 2) * S) else skip_offer(state.shown and H - (BAR - 4) * S or H) end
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
	-- clicks belong to the bar only where it is; everywhere else they stay mpv's (and uosc's, while a menu is open)
	local x0, y0, x1, y1 = W, H, 0, 0
	for _, s in ipairs(spots) do if s.id ~= 'leave' then x0, y0, x1, y1 = math.min(x0, s.x0), math.min(y0, s.y0), math.max(x1, s.x1), math.max(y1, s.y1) end end
	local over_leave = state.over == 'leave'
	if over_leave then for _, s in ipairs(spots) do if s.id == 'leave' then x0, y0, x1, y1 = s.x0, s.y0, s.x1, s.y1 end end end
	if x1 > x0 then
		mp.set_mouse_area(math.floor(x0), math.floor(y0), math.ceil(x1), math.ceil(y1), 'ap_bar')
		mp.enable_key_bindings('ap_bar', 'allow-hide-cursor')
	else
		mp.disable_key_bindings('ap_bar')
	end
end

-- drawn at most 30 times a second, and only when something changed
local due = false
local function redraw()
	if due then return end
	due = true
	mp.add_timeout(0.033, function() due = false; render() end)
end

-- ---- showing and hiding ----

local hider
local function show(seconds)
	state.shown = true
	state.until_ = mp.get_time() + (seconds or HIDE_AFTER)
	if not hider then
		hider = mp.add_periodic_timer(0.25, function()
			local on_bar = state.over and state.over ~= 'skip'
			if mp.get_time() < state.until_ or prop['pause'] or state.drag or on_bar or state.list then return end
			hider:kill()
			hider = nil
			state.shown = false
			redraw()
		end)
	end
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

mp.observe_property('mouse-pos', 'native', function(_, m)
	if not m then return end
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
	if e.event ~= 'up' or e.canceled or state.menu then return end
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
	seekable = 'bool', ['media-title'] = 'string', ['sub-scale'] = 'number', ['sub-delay'] = 'number', ['video-aspect-override'] = 'number', ['audio-device'] = 'string', ['track-list'] = 'native', ['demuxer-cache-state'] = 'native' }) do
	mp.observe_property(name, kind, function(_, v)
		local old = prop[name]
		prop[name] = v
		if name == 'pause' and old ~= nil then show()
		elseif name == 'volume' and old ~= nil and old ~= v then show()
		end
		if name == 'track-list' then start_language() end
		if state.shown and (name ~= 'time-pos' or math.floor(old or -1) ~= math.floor(v or -1)) then redraw() end
	end)
end

mp.observe_property('osd-dimensions', 'native', function(_, d)
	if not d then return end
	W, H = d.w, d.h
	S = math.max(0.7, math.min(2.5, (mp.get_property_number('display-hidpi-scale', 1) or 1) * (H > 1300 and 1.25 or 1)))
	redraw()
end)

-- uosc's menus take the whole window while they are open
mp.observe_property('user-data/uosc/menu/type', 'native', function(_, v)
	state.menu = v ~= nil and v ~= ''
	redraw()
end)

mp.register_event('seek', function() show(1.5) end)
mp.register_event('start-file', function() state.fresh = true end)
mp.register_event('file-loaded', function() show(4); start_language() end)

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
mp.register_script_message('ap-skip', function(kind, to)
	state.skip = kind and tonumber(to) and { kind = kind, to = tonumber(to) } or nil
	redraw()
end)
-- Esc: the open list goes first, then full screen, then the player
mp.add_key_binding(nil, 'esc', function()
	if state.list then list_back(); redraw() elseif prop['fullscreen'] then mp.set_property_bool('fullscreen', false) else mp.command('quit') end
end)
mp.add_key_binding('s', 'skip', function() if state.skip then mp.commandv('seek', state.skip.to, 'absolute') end end)
