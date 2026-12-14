package ru.eutonics.arart;

/** Meters in the AR world. The anchor's +Y is the outward wall normal. */
public final class WallGeometry {
    private WallGeometry() {}
    public static boolean validCm(float cm) {
        return Float.isFinite(cm) && cm >= 5f && cm <= 350f;
    }

    // Center crop without stretching. The bitmap starts at the top left.
    public static void textureUv(int pixelsWide, int pixelsHigh, float w, float h, float[] uv) {
        float ratio = (w * pixelsHigh) / (h * pixelsWide);
        float x = .5f * (1f - Math.min(1f, ratio));
        float y = .5f * (1f - Math.min(1f, 1f / ratio));
        uv[0] = x;     uv[1] = 1-y;
        uv[2] = 1-x;   uv[3] = 1-y;
        uv[4] = x;     uv[5] = y;
        uv[6] = 1-x;   uv[7] = y;
    }

    /** Column-major matrix from an XY quad [-0.5,+0.5] to a vertically aligned wall. */
    public static boolean model(float[] normal, float[] position, float widthCm,
                                float heightCm, float[] out) {
        if (!validCm(widthCm) || !validCm(heightCm)) return false;
        float len = (float)Math.sqrt(normal[0]*normal[0] + normal[1]*normal[1] + normal[2]*normal[2]);
        if (!Float.isFinite(len) || len < 0.001f) return false;
        float nx = normal[0]/len, ny = normal[1]/len, nz = normal[2]/len;
        float horizontal = (float)Math.sqrt(nx*nx + nz*nz);
        if (horizontal < 0.75f) return false; // Reject mostly horizontal surfaces.
        float rx = nz/horizontal, rz = -nx/horizontal;
        // up = normal cross right; its world-Y component is positive.
        float ux = ny*rz, uy = nz*rx - nx*rz, uz = -ny*rx;
        float w = widthCm/100f, h = heightCm/100f;
        out[0] = rx*w; out[1] = 0; out[2] = rz*w; out[3] = 0;
        out[4] = ux*h; out[5] = uy*h; out[6] = uz*h; out[7] = 0;
        out[8] = nx; out[9] = ny; out[10] = nz; out[11] = 0;
        out[12] = position[0]+nx*0.006f;
        out[13] = position[1]+ny*0.006f;
        out[14] = position[2]+nz*0.006f;
        out[15] = 1;
        return true;
    }
}
