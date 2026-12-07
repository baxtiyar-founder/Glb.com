package com.karoq.vehicle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import kotlin.math.abs

/**
 * Sof Android Native (Kotlin + OpenGL ES 3.0) GLB (glTF 2.0 Binary) yuklovchisi.
 * Tashqi 3D dvigatellarsiz `2019_skoda_karoq.glb` faylini to'g'ridan-to'g'ri GPU ga yuklaydi
 * va barcha Node/Mesh ID larni tezkor indeks bilan saqlaydi.
 */
class GlbModelLoader {

    data class MaterialData(
        val name: String,
        val baseColor: FloatArray,
        val metallic: Float,
        val roughness: Float,
        val isTransparent: Boolean,
        val textureIndex: Int,
        var glTextureId: Int = 0
    )

    data class PrimitiveData(
        val materialIndex: Int,
        val positions: FloatArray,
        val normals: FloatArray,
        val texCoords: FloatArray,
        val indices: IntArray,
        val indexCount: Int,
        var vaoId: Int = 0,
        var vboPosId: Int = 0,
        var vboNormId: Int = 0,
        var vboUvId: Int = 0,
        var iboId: Int = 0
    )

    data class MeshData(
        val index: Int,
        val name: String,
        val primitives: List<PrimitiveData>
    )

    data class NodeData(
        val index: Int,
        val name: String,
        val meshIndex: Int,
        val children: IntArray,
        val localMatrix: FloatArray,
        val runtimeMatrix: FloatArray = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    )

    data class LoadedGlbModel(
        val nodes: List<NodeData>,
        val rootNodeIndices: IntArray,
        val meshes: List<MeshData>,
        val materials: List<MaterialData>,
        val embeddedBitmaps: List<Bitmap?>,
        val nodeByName: Map<String, NodeData>,
        val meshByName: Map<String, MeshData>
    ) {
        fun findNodeById(nodeId: String): NodeData? = nodeByName[nodeId]
        fun findMeshById(meshId: String): MeshData? = meshByName[meshId]

        fun uploadToGpu() {
            for (i in embeddedBitmaps.indices) {
                val bmp = embeddedBitmaps[i] ?: continue
                val texIds = IntArray(1)
                GLES30.glGenTextures(1, texIds, 0)
                val texId = texIds[0]
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                bmp.recycle()

                for (mat in materials) {
                    if (mat.textureIndex == i) {
                        mat.glTextureId = texId
                    }
                }
            }

            val vaos = IntArray(1)
            val buffers = IntArray(4)
            for (mesh in meshes) {
                for (prim in mesh.primitives) {
                    GLES30.glGenVertexArrays(1, vaos, 0)
                    prim.vaoId = vaos[0]
                    GLES30.glBindVertexArray(prim.vaoId)

                    GLES30.glGenBuffers(4, buffers, 0)
                    prim.vboPosId = buffers[0]
                    prim.vboNormId = buffers[1]
                    prim.vboUvId = buffers[2]
                    prim.iboId = buffers[3]

                    val posBuf = floatBuffer(prim.positions)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, prim.vboPosId)
                    GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, prim.positions.size * 4, posBuf, GLES30.GL_STATIC_DRAW)
                    GLES30.glEnableVertexAttribArray(0)
                    GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)

                    val normBuf = floatBuffer(prim.normals)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, prim.vboNormId)
                    GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, prim.normals.size * 4, normBuf, GLES30.GL_STATIC_DRAW)
                    GLES30.glEnableVertexAttribArray(1)
                    GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, 0)

                    val uvBuf = floatBuffer(prim.texCoords)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, prim.vboUvId)
                    GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, prim.texCoords.size * 4, uvBuf, GLES30.GL_STATIC_DRAW)
                    GLES30.glEnableVertexAttribArray(2)
                    GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 0, 0)

                    val idxBuf = intBuffer(prim.indices)
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, prim.iboId)
                    GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, prim.indices.size * 4, idxBuf, GLES30.GL_STATIC_DRAW)

                    GLES30.glBindVertexArray(0)
                }
            }
        }

        fun releaseGpu() {
            val texs = materials.mapNotNull { if (it.glTextureId != 0) it.glTextureId else null }.distinct().toIntArray()
            if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
            for (mesh in meshes) {
                for (prim in mesh.primitives) {
                    if (prim.vaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(prim.vaoId), 0)
                    val bufs = intArrayOf(prim.vboPosId, prim.vboNormId, prim.vboUvId, prim.iboId)
                    GLES30.glDeleteBuffers(4, bufs, 0)
                }
            }
        }
    }

    fun loadFromAssetsOrRemote(context: Context): LoadedGlbModel {
        val cacheFile = File(context.cacheDir, KaroqNodeIds.ASSET_FILE_NAME)
        val rawBytes: ByteArray = try {
            context.assets.open(KaroqNodeIds.ASSET_FILE_NAME).use { readAllBytes(it) }
        } catch (_: Exception) {
            if (cacheFile.exists() && cacheFile.length() > 1024L) {
                cacheFile.readBytes()
            } else {
                val downloaded = downloadBytes(KaroqNodeIds.MODEL_URL_MAIN)
                    ?: downloadBytes(KaroqNodeIds.MODEL_URL_COMMIT)
                    ?: error("2019_skoda_karoq.glb topilmadi (assets yoki tarmoqda mavjud emas)")
                cacheFile.writeBytes(downloaded)
                downloaded
            }
        }
        return parseGlb(rawBytes)
    }

    fun parseGlb(bytes: ByteArray): LoadedGlbModel {
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = header.int
        require(magic == 0x46546C67) { "Noto'g'ri GLB sarlavhasi" }
        val version = header.int
        require(version == 2) { "Faqat glTF 2.0 qo'llab-quvvatlanadi" }
        header.int // total length

        var jsonText = ""
        var binChunkOffset = 0
        var binChunkLength = 0

        while (header.hasRemaining()) {
            val chunkLen = header.int
            val chunkType = header.int
            val chunkStart = header.position()
            if (chunkType == 0x4E4F534A) { // JSON
                jsonText = String(bytes, chunkStart, chunkLen, Charsets.UTF_8)
            } else if (chunkType == 0x004E4942) { // BIN
                binChunkOffset = chunkStart
                binChunkLength = chunkLen
            }
            header.position(chunkStart + chunkLen)
        }

        val gltf = JSONObject(jsonText)
        val bufferViews = gltf.optJSONArray("bufferViews") ?: JSONArray()
        val accessors = gltf.optJSONArray("accessors") ?: JSONArray()
        val binSlice = ByteBuffer.wrap(bytes, binChunkOffset, binChunkLength).order(ByteOrder.LITTLE_ENDIAN)

        // Images
        val imagesArr = gltf.optJSONArray("images") ?: JSONArray()
        val texturesArr = gltf.optJSONArray("textures") ?: JSONArray()
        val bitmaps = ArrayList<Bitmap?>(imagesArr.length())
        for (i in 0 until imagesArr.length()) {
            val imgObj = imagesArr.getJSONObject(i)
            val bvIndex = imgObj.optInt("bufferView", -1)
            if (bvIndex >= 0) {
                val bv = bufferViews.getJSONObject(bvIndex)
                val offset = bv.optInt("byteOffset", 0)
                val len = bv.getInt("byteLength")
                val bmp = BitmapFactory.decodeByteArray(bytes, binChunkOffset + offset, len)
                bitmaps.add(bmp)
            } else {
                bitmaps.add(null)
            }
        }

        // Materials
        val materialsArr = gltf.optJSONArray("materials") ?: JSONArray()
        val materials = ArrayList<MaterialData>(materialsArr.length())
        for (i in 0 until materialsArr.length()) {
            val m = materialsArr.getJSONObject(i)
            val name = m.optString("name", "mat_$i")
            val pbr = m.optJSONObject("pbrMetallicRoughness")
            val baseColor = floatArrayOf(1f, 1f, 1f, 1f)
            var texImgIdx = -1
            var metallic = 0.1f
            var roughness = 0.35f
            if (pbr != null) {
                val bcf = pbr.optJSONArray("baseColorFactor")
                if (bcf != null && bcf.length() >= 4) {
                    for (c in 0..3) baseColor[c] = bcf.getDouble(c).toFloat()
                }
                metallic = pbr.optDouble("metallicFactor", 0.1).toFloat()
                roughness = pbr.optDouble("roughnessFactor", 0.35).toFloat()
                val bct = pbr.optJSONObject("baseColorTexture")
                if (bct != null) {
                    val texIdx = bct.getInt("index")
                    texImgIdx = texturesArr.getJSONObject(texIdx).optInt("source", -1)
                }
            }
            val alphaMode = m.optString("alphaMode", "OPAQUE")
            val transparent = alphaMode == "BLEND" || baseColor[3] < 0.98f || name.contains("glass", ignoreCase = true)
            materials.add(
                MaterialData(
                    name = name,
                    baseColor = baseColor,
                    metallic = metallic,
                    roughness = roughness,
                    isTransparent = transparent,
                    textureIndex = texImgIdx
                )
            )
        }

        // Meshes
        val meshesArr = gltf.optJSONArray("meshes") ?: JSONArray()
        val meshes = ArrayList<MeshData>(meshesArr.length())
        val meshByName = HashMap<String, MeshData>()
        for (i in 0 until meshesArr.length()) {
            val meshObj = meshesArr.getJSONObject(i)
            val meshName = meshObj.optString("name", "mesh_$i")
            val primsArr = meshObj.getJSONArray("primitives")
            val primList = ArrayList<PrimitiveData>(primsArr.length())

            for (p in 0 until primsArr.length()) {
                val primObj = primsArr.getJSONObject(p)
                val attrs = primObj.getJSONObject("attributes")
                val posAccIdx = attrs.getInt("POSITION")
                val positions = readFloatAccessor(accessors, bufferViews, binSlice, binChunkOffset, posAccIdx, 3)
                val vertexCount = positions.size / 3

                val normals = if (attrs.has("NORMAL")) {
                    readFloatAccessor(accessors, bufferViews, binSlice, binChunkOffset, attrs.getInt("NORMAL"), 3)
                } else {
                    FloatArray(positions.size).apply {
                        for (v in 0 until vertexCount) this[v * 3 + 1] = 1f
                    }
                }

                val uvs = if (attrs.has("TEXCOORD_0")) {
                    readFloatAccessor(accessors, bufferViews, binSlice, binChunkOffset, attrs.getInt("TEXCOORD_0"), 2)
                } else {
                    FloatArray(vertexCount * 2)
                }

                val indices = if (primObj.has("indices")) {
                    readIndicesAccessor(accessors, bufferViews, binSlice, binChunkOffset, primObj.getInt("indices"))
                } else {
                    IntArray(vertexCount) { it }
                }

                primList.add(
                    PrimitiveData(
                        materialIndex = primObj.optInt("material", 0),
                        positions = positions,
                        normals = normals,
                        texCoords = uvs,
                        indices = indices,
                        indexCount = indices.size
                    )
                )
            }

            val meshData = MeshData(index = i, name = meshName, primitives = primList)
            meshes.add(meshData)
            meshByName[meshName] = meshData
        }

        // Nodes
        val nodesArr = gltf.optJSONArray("nodes") ?: JSONArray()
        val nodes = ArrayList<NodeData>(nodesArr.length())
        val nodeByName = HashMap<String, NodeData>()
        for (i in 0 until nodesArr.length()) {
            val nObj = nodesArr.getJSONObject(i)
            val name = nObj.optString("name", "node_$i")
            val meshIdx = nObj.optInt("mesh", -1)
            val childrenJson = nObj.optJSONArray("children")
            val children = if (childrenJson != null) {
                IntArray(childrenJson.length()) { childrenJson.getInt(it) }
            } else {
                IntArray(0)
            }

            val localMat = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
            val matJson = nObj.optJSONArray("matrix")
            if (matJson != null && matJson.length() == 16) {
                for (m in 0 until 16) {
                    localMat[m] = matJson.getDouble(m).toFloat()
                }
            } else {
                val tJson = nObj.optJSONArray("translation")
                val rJson = nObj.optJSONArray("rotation")
                val sJson = nObj.optJSONArray("scale")
                if (tJson != null) {
                    Matrix.translateM(
                        localMat, 0,
                        tJson.getDouble(0).toFloat(),
                        tJson.getDouble(1).toFloat(),
                        tJson.getDouble(2).toFloat()
                    )
                }
                if (rJson != null) {
                    val rotMat = quaternionToMatrix(
                        rJson.getDouble(0).toFloat(),
                        rJson.getDouble(1).toFloat(),
                        rJson.getDouble(2).toFloat(),
                        rJson.getDouble(3).toFloat()
                    )
                    val tmp = FloatArray(16)
                    Matrix.multiplyMM(tmp, 0, localMat, 0, rotMat, 0)
                    System.arraycopy(tmp, 0, localMat, 0, 16)
                }
                if (sJson != null) {
                    Matrix.scaleM(
                        localMat, 0,
                        sJson.getDouble(0).toFloat(),
                        sJson.getDouble(1).toFloat(),
                        sJson.getDouble(2).toFloat()
                    )
                }
            }

            val node = NodeData(
                index = i,
                name = name,
                meshIndex = meshIdx,
                children = children,
                localMatrix = localMat
            )
            nodes.add(node)
            nodeByName[name] = node
        }

        val scenesArr = gltf.optJSONArray("scenes") ?: JSONArray()
        val sceneIndex = gltf.optInt("scene", 0)
        val rootIndices = if (scenesArr.length() > 0) {
            val sNodes = scenesArr.getJSONObject(sceneIndex).getJSONArray("nodes")
            IntArray(sNodes.length()) { sNodes.getInt(it) }
        } else {
            intArrayOf(0)
        }

        return LoadedGlbModel(
            nodes = nodes,
            rootNodeIndices = rootIndices,
            meshes = meshes,
            materials = materials,
            embeddedBitmaps = bitmaps,
            nodeByName = nodeByName,
            meshByName = meshByName
        )
    }

    private fun readFloatAccessor(
        accessors: JSONArray,
        bufferViews: JSONArray,
        bin: ByteBuffer,
        binStart: Int,
        accessorIdx: Int,
        components: Int
    ): FloatArray {
        val acc = accessors.getJSONObject(accessorIdx)
        val count = acc.getInt("count")
        val accOffset = acc.optInt("byteOffset", 0)
        val bv = bufferViews.getJSONObject(acc.getInt("bufferView"))
        val bvOffset = bv.optInt("byteOffset", 0)
        val stride = bv.optInt("byteStride", components * 4)
        val out = FloatArray(count * components)

        val base = binStart + bvOffset + accOffset
        for (i in 0 until count) {
            val pos = base + i * stride
            for (c in 0 until components) {
                out[i * components + c] = bin.getFloat(pos + c * 4)
            }
        }
        return out
    }

    private fun readIndicesAccessor(
        accessors: JSONArray,
        bufferViews: JSONArray,
        bin: ByteBuffer,
        binStart: Int,
        accessorIdx: Int
    ): IntArray {
        val acc = accessors.getJSONObject(accessorIdx)
        val count = acc.getInt("count")
        val componentType = acc.getInt("componentType")
        val accOffset = acc.optInt("byteOffset", 0)
        val bv = bufferViews.getJSONObject(acc.getInt("bufferView"))
        val bvOffset = bv.optInt("byteOffset", 0)
        val base = binStart + bvOffset + accOffset
        val out = IntArray(count)

        when (componentType) {
            5121 -> { // UNSIGNED_BYTE
                for (i in 0 until count) out[i] = bin.get(base + i).toInt() and 0xFF
            }
            5123 -> { // UNSIGNED_SHORT
                for (i in 0 until count) out[i] = bin.getShort(base + i * 2).toInt() and 0xFFFF
            }
            5125 -> { // UNSIGNED_INT
                for (i in 0 until count) out[i] = bin.getInt(base + i * 4)
            }
            else -> error("Qo'llab-quvvatlanmaydigan indeks turi: $componentType")
        }
        return out
    }

    private fun quaternionToMatrix(x: Float, y: Float, z: Float, w: Float): FloatArray {
        val m = FloatArray(16)
        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val yz = y * z
        val wx = w * x
        val wy = w * y
        val wz = w * z

        m[0] = 1f - 2f * (yy + zz)
        m[1] = 2f * (xy + wz)
        m[2] = 2f * (xz - wy)
        m[3] = 0f

        m[4] = 2f * (xy - wz)
        m[5] = 1f - 2f * (xx + zz)
        m[6] = 2f * (yz + wx)
        m[7] = 0f

        m[8] = 2f * (xz + wy)
        m[9] = 2f * (yz - wx)
        m[10] = 1f - 2f * (xx + yy)
        m[11] = 0f

        m[12] = 0f
        m[13] = 0f
        m[14] = 0f
        m[15] = 1f
        return m
    }

    private fun downloadBytes(urlString: String): ByteArray? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 15000
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { readAllBytes(it) }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readAllBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        fun matrixDeterminant3x3(m: FloatArray): Float {
            return m[0] * (m[5] * m[10] - m[6] * m[9]) -
                m[4] * (m[1] * m[10] - m[2] * m[9]) +
                m[8] * (m[1] * m[6] - m[2] * m[5])
        }

        fun isMirroredMatrix(m: FloatArray): Boolean = matrixDeterminant3x3(m) < -0.0001f

        private fun floatBuffer(data: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(data)
                position(0)
            }

        private fun intBuffer(data: IntArray): IntBuffer =
            ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(data)
                position(0)
            }
    }
}
