package li.cil.oc.client.renderer.font

import li.cil.oc.Settings
import li.cil.oc.util.{ExtendedUnicodeHelper, PackedColor, RenderState, TextBuffer}
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11

/**
 * Base class for texture based font rendering.
 *
 * Provides common logic for the static one (using an existing texture) and the
 * dynamic one (generating textures on the fly from a font).
 */
abstract class TextureFontRenderer {
  /**
   * A monotonically increasing counter that is incremented whenever the
   * renderer's internal texture state is reset (e.g. on resource reload).
   * Consumers can use this to detect stale compiled display lists that
   * reference the old, now-invalid GL texture IDs.
   *
   * The default of 0 is intentional for renderers that use Minecraft-managed
   * textures (e.g. StaticFontRenderer), where the resource manager handles
   * texture lifecycle automatically and display lists remain valid across
   * reloads.  Subclasses that manage their own GL textures must override
   * this method and increment the value in their reinitialisation routine.
   */
  def generation: Int = 0

  /**
   * GL texture ID of a 1×1 opaque-white texture used in place of
   * glDisable(GL_TEXTURE_2D) during the background-colour rendering pass.
   *
   * In Angelica's GL 3.3 core-profile FFP emulation the glDisable call does
   * not actually suppress texture sampling in the shader, causing the
   * background quads to sample whatever texture happens to be bound (usually
   * the terrain/mod atlas).  Binding a plain-white texture instead produces
   * the same result as "no texture" under GL_MODULATE:
   *   output = white × vertex_color = vertex_color
   *
   * Subclasses that manage their own GL textures should call
   * initWhiteTexture() from their initialisation routine.  Until that is
   * done the field stays 0 and the old glDisable/glEnable path is used as a
   * fallback.
   */
  protected var whiteTexture: Int = 0

  /** Create (or re-create) the 1×1 white texture.  Safe to call repeatedly. */
  protected def initWhiteTexture() {
    val previousTextureBinding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
    try {
      if (whiteTexture != 0) {
        GL11.glDeleteTextures(whiteTexture)
      }
      whiteTexture = GL11.glGenTextures()
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, whiteTexture)
      GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
      GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
      val buf = BufferUtils.createByteBuffer(4)
      buf.put(0xff.toByte).put(0xff.toByte).put(0xff.toByte).put(0xff.toByte)
      buf.flip()
      GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf)
    }
    finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTextureBinding)
    }
  }

  protected final val basicChars = """☺☻♥♦♣♠•◘○◙♂♀♪♫☼►◄↕‼¶§▬↨↑↓→←∟↔▲▼ !"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\]^_`abcdefghijklmnopqrstuvwxyz{|}~⌂ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■"""

  def charRenderWidth = charWidth / 2

  def charRenderHeight = charHeight / 2

  /**
   * If drawString() is called inside display lists this should be called
   * beforehand, outside the display list, to ensure no characters have to
   * be generated inside the draw call.
   */
  def generateChars(chars: Array[Char]) {
    for (char <- chars) {
      generateChar(char)
    }
  }

  def generateChars(chars: Array[Int]) {
    for (char <- chars) {
      generateChar(char)
    }
  }

  def drawBuffer(buffer: TextBuffer, viewportWidth: Int, viewportHeight: Int) {
    val format = buffer.format

    GL11.glPushMatrix()
    GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)

    GL11.glScalef(0.5f, 0.5f, 1)

    GL11.glDepthMask(false)
    if (whiteTexture == 0) {
      initWhiteTexture()
    }
    // Bind a 1x1 white texture instead of disabling GL_TEXTURE_2D.
    // Under Angelica's GL 3.3 core-profile FFP emulation, glDisable(GL_TEXTURE_2D)
    // does not suppress texture sampling in the shader, which causes the background
    // quads to display whatever is currently bound (terrain/mod atlas).
    // With a white texture and GL_MODULATE: output = white * vertex_color = vertex_color,
    // giving the same result as the disable path but compatible with Angelica.
    GL11.glEnable(GL11.GL_TEXTURE_2D)
    GL11.glBindTexture(GL11.GL_TEXTURE_2D, whiteTexture)

    RenderState.checkError(getClass.getName + ".drawBuffer: configure state")

    // Background first. We try to merge adjacent backgrounds of the same
    // color to reduce the number of quads we have to draw.
    GL11.glBegin(GL11.GL_QUADS)
    for (y <- 0 until (viewportHeight min buffer.height)) {
      val color = buffer.color(y)
      var cbg = 0x000000
      var x = 0
      var width = 0
      for (col <- color.map(PackedColor.unpackBackground(_, format)) if x + width < viewportWidth) {
        if (col != cbg) {
          drawQuad(cbg, x, y, width)
          cbg = col
          x += width
          width = 0
        }
        width = width + 1
      }
      drawQuad(cbg, x, y, width)
    }
    GL11.glEnd()

    RenderState.checkError(getClass.getName + ".drawBuffer: background")

    // Ensure GL_TEXTURE_2D is enabled for the foreground (font texture) pass.
    // When we used the white-texture path above it was already enabled.
    GL11.glEnable(GL11.GL_TEXTURE_2D)

    if (Settings.get.textLinearFiltering) {
      GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
    }

    // Foreground second. We only have to flush when the color changes, so
    // unless every char has a different color this should be quite efficient.
    for (y <- 0 until (viewportHeight min buffer.height)) {
      val line = buffer.buffer(y)
      val color = buffer.color(y)
      val ty = y * charHeight
      for (i <- 0 until textureCount) {
        bindTexture(i)
        GL11.glBegin(GL11.GL_QUADS)
        var cfg = -1
        var tx = 0f
        for (n <- 0 until viewportWidth) {
          val ch = line(n)
          val col = PackedColor.unpackForeground(color(n), format)
          // Check if color changed.
          if (col != cfg) {
            cfg = col
            GL11.glColor3ub(
              ((cfg & 0xFF0000) >> 16).toByte,
              ((cfg & 0x00FF00) >> 8).toByte,
              ((cfg & 0x0000FF) >> 0).toByte)
          }
          // Don't render whitespace.
          if (ch != ' ') {
            drawChar(tx, ty, ch)
          }
          tx += charWidth
        }
        GL11.glEnd()
      }
    }

    RenderState.checkError(getClass.getName + ".drawBuffer: foreground")

    GL11.glPopAttrib()
    GL11.glPopMatrix()

    RenderState.checkError(getClass.getName + ".drawBuffer: leaving")
  }

  def drawString(s: String, x: Int, y: Int): Unit = {
    val sLength = ExtendedUnicodeHelper.length(s)

    GL11.glPushMatrix()
    GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)

    GL11.glTranslatef(x, y, 0)
    GL11.glScalef(0.5f, 0.5f, 1)
    GL11.glDepthMask(false)

    for (i <- 0 until textureCount) {
      bindTexture(i)
      GL11.glBegin(GL11.GL_QUADS)
      var tx = 0f
      var cx = 0
      for (n <- 0 until sLength) {
        val ch = s.codePointAt(cx)
        // Don't render whitespace.
        if (ch != ' ') {
          drawChar(tx, 0, ch)
        }
        tx += charWidth
        cx = s.offsetByCodePoints(cx, 1)
      }
      GL11.glEnd()
    }

    GL11.glPopAttrib()
    GL11.glPopMatrix()
  }

  protected def charWidth: Int

  protected def charHeight: Int

  protected def textureCount: Int

  protected def bindTexture(index: Int): Unit

  protected def generateChar(char: Int): Unit

  protected def drawChar(tx: Float, ty: Float, char: Int): Unit

  private def drawQuad(color: Int, x: Int, y: Int, width: Int) = if (color != 0 && width > 0) {
    val x0 = x * charWidth
    val x1 = (x + width) * charWidth
    val y0 = y * charHeight
    val y1 = (y + 1) * charHeight
    GL11.glColor3ub(((color >> 16) & 0xFF).toByte, ((color >> 8) & 0xFF).toByte, (color & 0xFF).toByte)
    GL11.glVertex3d(x0, y1, 0)
    GL11.glVertex3d(x1, y1, 0)
    GL11.glVertex3d(x1, y0, 0)
    GL11.glVertex3d(x0, y0, 0)
  }
}
