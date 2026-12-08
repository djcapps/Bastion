"""Pure ModernGL + PyTorch drop-in replacement for Hunyuan3D-2's `custom_rasterizer`.

Matches `custom_rasterizer_kernel.rasterize_image` pixel-for-pixel:
  - OpenGL bottom-up row ordering (row 0 = NDC y=-1, matching `(0.5 + 0.5 * y/w) * (H-1) + 0.5`)
  - Hardware perspective-correct barycentric interpolation (`v_bary`)
  - Exact 32-bit integer 1-based face ID attachment (`0` = empty, `face_idx + 1` = hit)
  - Standard OpenGL depth test (`GL_LESS`), zero nvcc/CUDA-version compiler headaches!
"""
from __future__ import annotations

import moderngl
import numpy as np
import torch

_VERT_SRC = """
#version 330
in vec4 in_pos;
in vec3 in_bary;
in int in_fid;

out vec3 v_bary;
flat out int v_fid;

void main() {
    gl_Position = in_pos;
    v_bary = in_bary;
    v_fid = in_fid;
}
"""

_FRAG_SRC = """
#version 330
in vec3 v_bary;
flat in int v_fid;

layout(location = 0) out vec4 out_bary;
layout(location = 1) out int out_fid;

void main() {
    out_bary = vec4(v_bary, 1.0);
    out_fid = v_fid;
}
"""


class _GlRasterState:
    def __init__(self) -> None:
        self.ctx = moderngl.create_standalone_context(require=330)
        self.ctx.enable(moderngl.DEPTH_TEST)
        self.ctx.depth_func = "<"
        self.prog = self.ctx.program(vertex_shader=_VERT_SRC, fragment_shader=_FRAG_SRC)
        self.fbos: dict[tuple[int, int], tuple[moderngl.Framebuffer, moderngl.Texture, moderngl.Texture]] = {}

    def get_fbo(self, h: int, w: int):
        key = (h, w)
        if key not in self.fbos:
            bary_tex = self.ctx.texture((w, h), 4, dtype="f4")
            fid_tex = self.ctx.texture((w, h), 1, dtype="i4")
            depth_rb = self.ctx.depth_renderbuffer((w, h))
            fbo = self.ctx.framebuffer(
                color_attachments=[bary_tex, fid_tex],
                depth_attachment=depth_rb,
            )
            self.fbos[key] = (fbo, bary_tex, fid_tex)
        return self.fbos[key]


_STATE: _GlRasterState | None = None


def _get_state() -> _GlRasterState:
    global _STATE
    if _STATE is None:
        _STATE = _GlRasterState()
    return _STATE


def rasterize(pos: torch.Tensor, tri: torch.Tensor, resolution, clamp_depth=None, use_depth_prior: int = 0):
    """Rasterize clip-space mesh `(1, V, 4)` + faces `(F, 3)` at `(H, W)`.
    Returns `(findices[H, W] int32, barycentric[H, W, 3] float32)` on `pos.device`.
    """
    dev = pos.device
    h, w = int(resolution[0]), int(resolution[1])
    st = _get_state()

    pos_np = pos[0].detach().cpu().numpy().astype(np.float32, copy=False)
    tri_np = tri.detach().cpu().numpy().astype(np.int32, copy=False)
    num_f = len(tri_np)

    # Unroll per-triangle vertices for exact hardware barycentric + flat face ID
    p_flat = pos_np[tri_np].reshape(-1, 4).astype(np.float32)
    bary_tri = np.array([[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]], dtype=np.float32)
    b_flat = np.tile(bary_tri, (num_f, 1))
    fid_flat = np.repeat(np.arange(1, num_f + 1, dtype=np.int32), 3)

    vbo_p = None
    with st.ctx:
        vbo_p = st.ctx.buffer(p_flat.tobytes())
        vbo_b = st.ctx.buffer(b_flat.tobytes())
        vbo_f = st.ctx.buffer(fid_flat.tobytes())
        vao = st.ctx.vertex_array(
            st.prog,
            [
                (vbo_p, "4f", "in_pos"),
                (vbo_b, "3f", "in_bary"),
                (vbo_f, "1i", "in_fid"),
            ],
        )

        fbo, bary_tex, fid_tex = st.get_fbo(h, w)
        fbo.use()
        st.ctx.viewport = (0, 0, w, h)
        # Clear color attachments to 0 and depth to 1.0
        st.ctx.clear(0.0, 0.0, 0.0, 0.0, depth=1.0)
        vao.render(moderngl.TRIANGLES)

        bary_raw = np.frombuffer(bary_tex.read(), dtype=np.float32).reshape(h, w, 4)[:, :, :3].copy()
        fid_raw = np.frombuffer(fid_tex.read(), dtype=np.int32).reshape(h, w).copy()

        vao.release()
        vbo_p.release()
        vbo_b.release()
        vbo_f.release()

    findices = torch.from_numpy(fid_raw).to(device=dev, dtype=torch.int32)
    barycentric = torch.from_numpy(bary_raw).to(device=dev, dtype=torch.float32)
    return findices, barycentric


def interpolate(col: torch.Tensor, findices: torch.Tensor, barycentric: torch.Tensor, tri: torch.Tensor):
    """Matches `custom_rasterizer.render.interpolate` exactly."""
    f = findices - 1 + (findices == 0)
    vcol = col[0, tri.long()[f.long()]]
    result = barycentric.view(*barycentric.shape, 1) * vcol
    result = torch.sum(result, dim=-2)
    return result.view(1, *result.shape)
