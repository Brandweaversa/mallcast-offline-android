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
    private val onMediaChanged: () -> Unit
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
                    if (authorized(session)) listResponse() else forbidden()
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

    private fun listResponse(): Response {
        mediaDirectory.mkdirs()
        val files = mediaDirectory.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in supportedExtensions }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
        val entries = files.joinToString(",") {
            "{\"name\":\"" + jsonEscape(it.name) + "\",\"bytes\":" + it.length() + "}"
        }
        return jsonResponse("{\"ok\":true,\"count\":" + files.size + ",\"files\":[" + entries + "]}")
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
<html lang="en">
<head>
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta charset="utf-8">
<title>MallCast Local Wi-Fi Setup</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#091522;color:#f4f8fc;font:16px system-ui,Arial,sans-serif;padding:22px}
main{max-width:760px;margin:0 auto}h1{font-size:27px;margin:8px 0}p{color:#b8c7d7;line-height:1.5}
.card{background:#14283b;border:1px solid #35516b;border-radius:18px;padding:18px;margin:16px 0}
input,button{font:inherit;border-radius:10px;padding:12px;border:0}input{max-width:100%;background:#fff;color:#111}button{background:#5b9bd0;color:#071522;font-weight:700;margin:5px 4px 5px 0}
button.danger{background:#b95d65;color:#fff}.muted{font-size:13px;color:#9eb0c2}.item{display:flex;gap:10px;align-items:center;justify-content:space-between;border-top:1px solid #35516b;padding:10px 0;overflow-wrap:anywhere}.item span{flex:1}
#manager{display:none}#message{min-height:24px;color:#a9d9ff}
</style>
</head>
<body><main>
<h1 id="deviceTitle">MallCast Offline</h1><p id="deviceInfo">Local Wi-Fi media manager. Uploads are saved directly on this TV box and continue playing without internet.</p>
<section class="card" id="login"><h2>Connect</h2><p>Enter the six-digit PIN displayed on the TV.</p><input id="pin" inputmode="numeric" maxlength="6" placeholder="6-digit PIN"><button onclick="connect()">Connect</button><div id="message"></div></section>
<section class="card" id="manager"><h2>Upload adverts</h2><p>Choose images or videos from this phone or computer. You can select multiple files.</p>
<input id="files" type="file" accept="image/*,video/*" multiple><button onclick="upload()">Upload selected media</button><p class="muted">Supported: JPG, PNG, WebP, GIF, MP4, M4V, 3GP, WebM and MKV. Maximum 512 MB per file.</p>
<h2>TV playlist <small id="count"></small></h2><div id="items"></div><button class="danger" onclick="clearAll()">Clear entire playlist</button><p class="muted">Removing or clearing files also removes them from the TV box's local playlist.</p>
</section></main>
<script>
let pin="";
const msg=(s)=>document.getElementById('message').textContent=s;
async function connect(){pin=document.getElementById('pin').value.trim();if(!/^\d{6}$/.test(pin)){msg('Enter the six-digit PIN shown on the TV.');return;}
try{const d=await fetch('/api/device').then(r=>r.json());document.getElementById('deviceTitle').textContent=d.name;document.getElementById('deviceInfo').textContent='Selected TV: '+d.name+' · Device ID: '+d.id.slice(0,8).toUpperCase()+' · This playlist is stored only on this TV box.';const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw new Error('Incorrect PIN or connection failed');document.getElementById('login').style.display='none';document.getElementById('manager').style.display='block';msg('Connected to '+d.name);render(await r.json());}catch(e){msg(e.message);}}
async function refresh(){const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw new Error('Could not load playlist');render(await r.json());}
function render(data){document.getElementById('count').textContent='('+data.count+' items)';const root=document.getElementById('items');root.innerHTML='';if(!data.files.length){root.textContent='No media uploaded yet.';return;}for(const f of data.files){const row=document.createElement('div');row.className='item';const label=document.createElement('span');label.textContent=f.name+' · '+(f.bytes/1048576).toFixed(1)+' MB';const del=document.createElement('button');del.className='danger';del.textContent='Remove';del.onclick=()=>removeFile(f.name);row.append(label,del);root.append(row);}}
async function upload(){const selected=[...document.getElementById('files').files];if(!selected.length){alert('Choose at least one image or video.');return;}for(let i=0;i<selected.length;i++){const f=selected[i];msg('Uploading '+(i+1)+' of '+selected.length+': '+f.name);const form=new FormData();form.append('media',f,f.name);const url='/upload?pin='+encodeURIComponent(pin)+'&filename='+encodeURIComponent(f.name);const r=await fetch(url,{method:'POST',body:form});if(!r.ok){msg('Upload failed for '+f.name+': '+await r.text());return;}}document.getElementById('files').value='';msg('Upload complete.');await refresh();}
async function removeFile(name){if(!confirm('Remove '+name+' from the TV box?'))return;const r=await fetch('/api/delete?pin='+encodeURIComponent(pin)+'&name='+encodeURIComponent(name),{method:'POST'});if(!r.ok){msg(await r.text());return;}await refresh();}
async function clearAll(){if(!confirm('Delete every item in the TV playlist?'))return;const r=await fetch('/api/clear?pin='+encodeURIComponent(pin),{method:'POST'});if(!r.ok){msg(await r.text());return;}await refresh();}
</script></body></html>
    """.trimIndent()
}
