package za.co.mallcast.offline

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.security.MessageDigest

/**
 * PIN-protected media manager available to devices on the same local network.
 * Uploaded files are copied into the same private playlist directory as USB imports.
 */
class LocalWifiServer(
    private val mediaDirectory: File,
    private val pin: String,
    private val deviceId: String,
    private val deviceName: () -> String,
    private val playlistFiles: () -> List<File>,
    private val settingsJson: () -> String,
    private val onMediaChanged: () -> Unit,
    private val onApplyRemote: (String) -> Unit
) : NanoHTTPD("0.0.0.0", 8765) {

    private val supportedExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "m4v", "3gp", "webm", "mkv")
    private val maxUploadBytes = 512L * 1024L * 1024L

    override fun serve(session: IHTTPSession): Response {
        return try {
            when {
                session.method == Method.GET && session.uri == "/" ->
                    newFixedLengthResponse(Response.Status.OK, MIME_HTML, page)
                session.method == Method.GET && session.uri == "/api/device" -> deviceResponse()
                session.method == Method.GET && session.uri == "/api/list" ->
                    if (authorized(session)) listResponse(session) else forbidden()
                session.method == Method.GET && session.uri == "/media" ->
                    if (authorized(session)) mediaResponse(session) else forbidden()
                session.method == Method.POST && session.uri == "/api/apply" -> applyRemote(session)
                session.method == Method.POST && session.uri == "/upload" -> upload(session)
                session.method == Method.POST && session.uri == "/api/delete" -> delete(session)
                session.method == Method.POST && session.uri == "/api/clear" -> clear(session)
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
            }
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Request failed: " + (e.message ?: "unknown error"))
        }
    }

    private fun authorized(session: IHTTPSession): Boolean {
        val supplied = session.parameters["pin"]?.firstOrNull() ?: return false
        return MessageDigest.isEqual(pin.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8))
    }

    private fun forbidden(): Response =
        newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Incorrect PIN")

    private fun upload(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val length = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (length > maxUploadBytes) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "File is larger than the 512 MB limit")
        }

        val tempFiles = HashMap<String, String>()
        session.parseBody(tempFiles)
        val tempPath = tempFiles["media"]
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "No media file received")
        val requestedName = session.parameters["filename"]?.firstOrNull() ?: ("media_" + System.currentTimeMillis())
        val safeName = requestedName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(100)
        val extension = safeName.substringAfterLast('.', "").lowercase()
        if (extension !in supportedExtensions) {
            File(tempPath).delete()
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Only supported image and video files can be uploaded")
        }

        mediaDirectory.mkdirs()
        val destination = uniqueTarget(safeName)
        val source = File(tempPath)
        if (!source.exists() || source.length() <= 0L) {
            source.delete()
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "The uploaded file was empty")
        }
        source.copyTo(destination, overwrite = false)
        source.delete()
        onMediaChanged()
        return jsonResponse("{\"ok\":true,\"name\":\"" + jsonEscape(destination.name) + "\",\"bytes\":" + destination.length() + "}")
    }

    private fun deviceResponse(): Response = jsonResponse("""{"ok":true,"id":"${jsonEscape(deviceId)}","name":"${jsonEscape(deviceName())}"}""")

    private fun listResponse(session: IHTTPSession): Response {
        mediaDirectory.mkdirs()
        val files = playlistFiles().filter { it.isFile && it.exists() && it.extension.lowercase() in supportedExtensions }
        val pinValue = session.parameters["pin"]?.firstOrNull() ?: ""
        val entries = files.joinToString(",") { file ->
            val kind = if (file.extension.lowercase() in setOf("mp4", "m4v", "3gp", "webm", "mkv")) "video" else "image"
            "{\"name\":\"" + jsonEscape(file.name) + "\",\"bytes\":" + file.length() + ",\"kind\":\"" + kind + "\",\"url\":\"/media?pin=" + pinValue + "&name=" + java.net.URLEncoder.encode(file.name, "UTF-8") + "\"}"
        }
        return jsonResponse("{\"ok\":true,\"count\":" + files.size + ",\"files\":[" + entries + "],\"settings\":" + settingsJson() + "}")
    }

    private fun mediaResponse(session: IHTTPSession): Response {
        val name = session.parameters["name"]?.firstOrNull() ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing file name")
        if (name != File(name).name) return forbidden()
        val file = File(mediaDirectory, name)
        if (!file.isFile || file.extension.lowercase() !in supportedExtensions) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        val mime = when (file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"; "3gp" -> "video/3gpp"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
            else -> "application/octet-stream"
        }
        return newFixedLengthResponse(Response.Status.OK, mime, java.io.FileInputStream(file), file.length())
    }

    private fun applyRemote(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val body = HashMap<String, String>()
        session.parseBody(body)
        val payload = body["postData"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing settings")
        if (payload.length > 64_000) return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Settings payload too large")
        onApplyRemote(payload)
        return jsonResponse("{\"ok\":true}")
    }
    private fun delete(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val name = session.parameters["name"]?.firstOrNull()
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing file name")
        if (name != File(name).name) return forbidden()
        val target = File(mediaDirectory, name)
        if (!target.isFile || target.extension.lowercase() !in supportedExtensions || !target.delete()) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        }
        onMediaChanged()
        return jsonResponse("{\"ok\":true}")
    }

    private fun clear(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        mediaDirectory.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in supportedExtensions }
            ?.forEach { it.delete() }
        onMediaChanged()
        return jsonResponse("{\"ok\":true}")
    }

    private fun uniqueTarget(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        var candidate = File(mediaDirectory, name)
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(mediaDirectory, base + "_" + suffix + "." + extension)
            suffix++
        }
        return candidate
    }

    private fun jsonResponse(body: String): Response =
        newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body)

    private fun jsonEscape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    private val page = """
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>MallCast TV Remote</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#081522;color:#f5f8fc;font:15px system-ui;padding:14px}main{max-width:900px;margin:auto}h1{font-size:25px;margin:6px 0}h2{font-size:18px;margin:8px 0 12px}.sub{color:#a9bdce;font-size:13px}.card{background:#14283b;border:1px solid #35516b;border-radius:17px;padding:15px;margin:12px 0}
input,select,button{font:inherit;border-radius:10px;padding:11px;border:0}input,select{background:#f5f7fa;color:#14202b;max-width:100%}button{background:#70b7ed;color:#071522;font-weight:700;cursor:pointer;margin:4px 2px}button.red{background:#bd6470;color:white}button.primary{background:#8ed5b3;width:100%;padding:14px;font-size:17px}
#manager{display:none}#message{min-height:22px;color:#a9d9ff}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(135px,1fr));gap:10px}.tile{background:#20394f;border:1px solid #416078;border-radius:13px;padding:8px;min-width:0}.tile.drag{opacity:.4}.thumb{width:100%;height:125px;object-fit:contain;background:#071522;border-radius:8px}.fname{font-size:12px;overflow-wrap:anywhere;min-height:34px;margin:7px 0}.actions{display:flex;gap:3px;flex-wrap:wrap}.actions button{flex:1;padding:8px;font-size:12px}.settings{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:12px}.field{display:flex;flex-direction:column;gap:6px}.field label{font-size:13px;color:#c5d4e0}.field input[type=range]{width:100%;padding:0}.field select{width:100%}.bar{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
</style></head><body><main><h1 id="deviceTitle">MallCast TV Remote</h1><p class="sub" id="deviceInfo">Connect to the TV box's local Wi-Fi address.</p>
<section class="card" id="login"><h2>Connect to TV</h2><p class="sub">Enter the six-digit PIN shown on the TV box.</p><div class="bar"><input id="pin" inputmode="numeric" maxlength="6" placeholder="6-digit PIN"><button onclick="connect()">Connect</button></div><div id="message"></div></section>
<section id="manager">
<div class="card"><h2>Current TV playlist <span class="sub" id="count"></span></h2><p class="sub">Drag tiles to reorder the actual playlist on this TV. Changes are sent when you press Apply to TV.</p><div id="items" class="grid"></div>
<div class="bar"><input id="files" type="file" accept="image/*,video/*" multiple><button onclick="upload()">Upload media</button></div><button class="red" onclick="clearAll()">Clear playlist</button></div>
<div class="card"><h2>Playback settings</h2><div class="settings">
<div class="field"><label>Image duration: <b id="durationText">10 sec</b></label><input id="duration" type="range" min="1" max="300" value="10" oninput="durationText.textContent=this.value+' sec'"></div>
<div class="field"><label>Playlist order</label><select id="order"><option>Import order</option><option>Name A–Z</option><option>Name Z–A</option></select></div>
<div class="field"><label>Transition</label><select id="transition"><option>Random</option><option>Fade</option><option>Slide Left</option><option>Slide Right</option><option>Slide Up</option><option>Slide Down</option><option>Zoom In</option><option>Zoom Out</option><option>Rotate</option><option>Bounce</option><option>Drift</option><option>Curtain</option><option>Flip X</option><option>Flip Y</option><option>Ripple</option><option>Ken Burns</option><option>None</option></select></div>
<div class="field"><label>Animation speed: <b id="speedText">900 ms</b></label><input id="speed" type="range" min="200" max="3000" step="100" value="900" oninput="speedText.textContent=this.value+' ms'"></div>
<div class="field"><label>Image display</label><select id="fit"><option>Fit</option><option>Fill / Crop</option></select></div>
<div class="field"><label>Playback rotation</label><select id="rotation"><option value="0">0° — Normal landscape</option><option value="90">90° — Portrait clockwise</option><option value="180">180° — Upside down</option><option value="270">270° — Portrait counter-clockwise</option></select></div>
</div><button class="primary" onclick="apply()">Apply to TV now</button><p class="sub">The TV keeps playing. The updated playlist and settings are saved on the TV box.</p></div>
</section></main>
<script>
let pin='',files=[],dragFrom=-1;
const $=id=>document.getElementById(id),msg=s=>$('message').textContent=s;
async function connect(){pin=$('pin').value.trim();if(!/^\d{6}$/.test(pin)){msg('Enter the six-digit PIN.');return;}try{const d=await fetch('/api/device').then(r=>r.json());const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw Error('Incorrect PIN');$('deviceTitle').textContent=d.name;$('deviceInfo').textContent='Connected TV: '+d.name+' · ID '+d.id.slice(0,8).toUpperCase();$('login').style.display='none';$('manager').style.display='block';await refresh();msg('Connected.');}catch(e){msg(e.message);}}
async function refresh(){const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw Error('Could not read TV playlist');const d=await r.json();files=d.files;$('count').textContent='('+files.length+' items)';render();if(d.settings){$('duration').value=d.settings.duration/1000;$('durationText').textContent=$('duration').value+' sec';$('order').value=d.settings.order;$('transition').value=d.settings.transition;$('speed').value=d.settings.speed;$('speedText').textContent=$('speed').value+' ms';$('fit').value=d.settings.fit;$('rotation').value=d.settings.rotation;}}
function moveTile(to){if(dragFrom<0||dragFrom===to)return;const x=files.splice(dragFrom,1)[0];files.splice(to,0,x);dragFrom=-1;render()}\nfunction render(){const root=$('items');root.innerHTML='';if(!files.length){root.textContent='No media on this TV yet.';return;}files.forEach((f,i)=>{const tile=document.createElement('div');tile.className='tile';tile.draggable=true;tile.ondragstart=()=>{dragFrom=i;tile.classList.add('drag')};tile.ondragend=()=>tile.classList.remove('drag');tile.ondragover=e=>e.preventDefault();tile.ondrop=e=>{e.preventDefault();moveTile(i)};tile.ontouchstart=()=>{dragFrom=i};tile.ontouchmove=e=>{if(dragFrom>=0)e.preventDefault()};tile.ontouchend=e=>{const t=e.changedTouches[0],target=document.elementFromPoint(t.clientX,t.clientY)?.closest('.tile'),to=target?[...root.children].indexOf(target):-1;if(to>=0)moveTile(to)};const media=f.kind==='video'?document.createElement('video'):document.createElement('img');media.className='thumb';media.src=f.url;if(f.kind==='video'){media.muted=true;media.playsInline=true;media.preload='metadata';media.onloadedmetadata=()=>{try{media.currentTime=.1}catch(e){}}}const name=document.createElement('div');name.className='fname';name.textContent=(i+1)+'. '+f.name;const actions=document.createElement('div');actions.className='actions';const del=document.createElement('button');del.className='red';del.textContent='Remove';del.onclick=()=>removeFile(f.name);actions.append(del);tile.append(media,name,actions);root.append(tile);});}
async function upload(){const selected=[...$('files').files];if(!selected.length)return alert('Choose media first.');for(let i=0;i<selected.length;i++){msg('Uploading '+(i+1)+'/'+selected.length+' '+selected[i].name);const fd=new FormData();fd.append('media',selected[i],selected[i].name);const r=await fetch('/upload?pin='+encodeURIComponent(pin)+'&filename='+encodeURIComponent(selected[i].name),{method:'POST',body:fd});if(!r.ok){msg('Upload failed: '+await r.text());return;}}$('files').value='';await refresh();msg('Upload complete. Press Apply to TV to commit your playlist order.');}
async function removeFile(name){if(!confirm('Delete '+name+' from the TV?'))return;const r=await fetch('/api/delete?pin='+encodeURIComponent(pin)+'&name='+encodeURIComponent(name),{method:'POST'});if(!r.ok){msg(await r.text());return;}await refresh();}
async function clearAll(){if(!confirm('Delete every file from this TV?'))return;const r=await fetch('/api/clear?pin='+encodeURIComponent(pin),{method:'POST'});if(r.ok)await refresh();else msg(await r.text());}
async function apply(){const payload={names:files.map(f=>f.name),duration:Number($('duration').value)*1000,order:$('order').value,transition:$('transition').value,speed:Number($('speed').value),fit:$('fit').value,rotation:Number($('rotation').value)};msg('Applying changes to TV…');const r=await fetch('/api/apply?pin='+encodeURIComponent(pin),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});if(!r.ok){msg('Apply failed: '+await r.text());return;}msg('Applied to TV. Playback continues with the updated playlist and settings.');}
</script></body></html>
    """.trimIndent()
}
