"""Numerical checks only. No test images or measurements are exported."""
from pathlib import Path
from types import SimpleNamespace as NS
import unittest

import stability as st
import numpy as np
from scipy import ndimage as nd


class MetricTest(unittest.TestCase):
    def setUp(self):
        self.y, self.x = np.mgrid[:320, :480].astype(np.float32)

    def field(self, x, y):
        return (112 + 18*np.sin(.098*x+.02*y) + 12*np.cos(.08*y-.03*x)
                + 8*np.sin(.14*x+.21*y) + 5*np.cos(.33*x-.16*y)
                + 5*np.cos(.07*x-.3*y))

    def make_grid(self, mode="fixed", pan=False):
        # Geometry only, no file I/O. Use the normal grid construction.
        from unittest.mock import patch
        cap = NS(files=[None], sweep=[0,0,0,8 if pan else 0,0], mode=mode, pose={"fov": 77})
        args = NS(tile=40, scale=1, roi=(0,0,1,1))
        with patch.object(st.Image,"open") as opened:
            opened.return_value.__enter__.return_value.size=(480,320)
            return st.Grid(cap, args)

    def frame(self, g, signal, yaw=0.):
        frame = NS(basis=st.camera_basis(yaw,-28))
        frame.y = nd.gaussian_filter(signal, .72)
        frame.low = nd.gaussian_filter(signal,2.3)
        frame.samples = g.tiles(frame.y)
        frame.detail = st.magnitude(frame.samples-g.tiles(frame.low))
        frame.contrast = frame.samples.std(axis=1)
        frame.spline = nd.spline_filter(frame.y,order=3,output=np.float32,mode="mirror")
        frame.pyramid = [frame.low,frame.y]
        if g.wide:
            frame.pyramid.insert(0,nd.gaussian_filter(signal,5.))
        return frame

    def measure(self, grid, signals, yaw=(0.,0.,0.), reference=None):
        a,b,c = [self.frame(grid,s,y) for s,y in zip(signals,yaw)]
        _,prev=st.links(a,b,grid)
        nxt,_=st.links(b,c,grid)
        refs=[self.frame(grid,s) for s in reference] if reference is not None else None
        return st.statistics(1,grid,b,prev,nxt,refs)[0]

    def test_global_weather_brightness(self):
        f=self.field(self.x,self.y)
        r=self.measure(self.make_grid("weather"),[.96*f-3.,f,1.04*f+3.])
        self.assertLess(r["reversal_p95"],.02)
        self.assertLess(r["jump_p95"],.1)
        self.assertGreater(r["brightness_step"],5)

    def test_texture_flicker(self):
        f=self.field(self.x,self.y)
        pulse=5*np.sin(.67*self.x+.8*self.y)
        r=self.measure(self.make_grid(),[f,f+pulse,f])
        self.assertGreater(r["reversal_rms"],2.)
        self.assertGreater(r["tracked_pct"],90.)

    def test_one_way_jump(self):
        f=self.field(self.x,self.y)
        g=f+12*(self.x<120)
        r=self.measure(self.make_grid(),[f,g,g])
        self.assertLess(r["reversal_p95"],.05)
        self.assertGreater(r["jump_p95"],9.)

    def test_blur_does_not_count_as_detail(self):
        f=self.field(self.x,self.y)
        r=self.measure(self.make_grid(),[f]*3)
        for sigma in (2.,4.,6.):
            smooth=nd.gaussian_filter(f,sigma)
            m=self.measure(self.make_grid(),[smooth]*3)
            self.assertLess(m["detail_ratio"],r["detail_ratio"])
            self.assertLess(m["detail_p90"],r["detail_p90"])
            r=m

    def test_camera_rotation(self):
        g=self.make_grid("pan",pan=True)
        signals=[]
        for angle in (-.72,0.,.72):
            h=g.K@st.camera_basis(0,-28).T@st.camera_basis(angle,-28)@g.Kinv
            x,y=st.project(h.astype(np.float32),self.x,self.y)
            signals.append(self.field(x,y))
        r=self.measure(g,signals,(-.72,0.,.72))
        self.assertGreater(r["raw_rms"],3)
        self.assertLess(r["rotation_rms"],.15)
        self.assertLess(r["reversal_p95"],.06)

    def test_translation(self):
        seq=[self.field(self.x+4.3*i,self.y-2.2*i) for i in (-1,0,1)]
        r=self.measure(self.make_grid("translate"),seq)
        self.assertAlmostEqual(r["motion_px"],np.hypot(4.3,2.2),delta=.2)
        self.assertLess(r["jump_p95"],.2)
        self.assertLess(r["reversal_p95"],.1)
        self.assertIsNone(r["lag_reference"])

    def test_parallax(self):
        speed=np.where(self.y < 170, 4.3, -2.8).astype(np.float32)
        seq=[self.field(self.x+speed*i,self.y-1.1*i) for i in (-1,0,1)]
        r=self.measure(self.make_grid("flight"),seq)
        self.assertGreater(r["tracked_pct"],40.)
        self.assertLess(r["reversal_p95"],.25)

    def test_steady_lag_needs_reference(self):
        seq=[self.field(self.x+4*i,self.y) for i in (-2,-1,0,1)]
        lagged=[.8*a+.2*b for a,b in zip(seq[1:],seq)]
        r=self.measure(self.make_grid("translate"),lagged,reference=seq[1:])
        self.assertAlmostEqual(r["lag_reference"],.2,delta=.01)
        self.assertLess(abs(r["trail_bias"]),.01)

    def test_small_shift_reference(self):
        seq=[self.field(self.x+.45*i,self.y) for i in (-2,-1,0,1)]
        lagged=[.85*a+.15*b for a,b in zip(seq[1:],seq)]
        r=self.measure(self.make_grid("fixed"),lagged,reference=seq[1:])
        self.assertAlmostEqual(r["lag_reference"],.15,delta=.01)

    def test_symmetric_blur_is_not_past_bias(self):
        previous,current,future=[self.field(self.x+4*i,self.y) for i in (-1,0,1)]
        correction=.15*(previous+future-2*current)
        y=correction.reshape(96,-1)
        lag,_,_=st.lag_fit(y,(previous-current).reshape(y.shape),(future-current).reshape(y.shape),
                           np.ones(len(y),dtype=bool))
        self.assertLess(abs(lag),.001)


class InputTest(unittest.TestCase):
    @unittest.skipUnless(st.JAVA.exists(), "run from a Kavora checkout for camera tests")
    def test_camera_classes(self):
        from unittest.mock import patch
        args = NS(mode="auto",source=st.JAVA,fov=77.,pitch=None,turn=None)
        for name,mode in (("cloud_pan","pan"), ("cloud_front","weather"),
                          ("cloud_plain","fixed"), ("cloud_ascent","flight")):
            args.scene=name
            files=[Path(f"{name}-{i:03d}.png") for i in range(3)]
            with patch.object(Path,"glob",return_value=files):
                cap=st.load_capture(Path("unpopulated"),args)
            self.assertEqual(cap.mode,mode)
            if mode=="pan":
                self.assertGreater(abs(cap.sweep[3]),0.)

    @unittest.skipUnless(st.JAVA.exists(), "run from a Kavora checkout for duration tests")
    def test_capture_duration(self):
        run = {"burst": 12}
        self.assertEqual(st.duration(st.JAVA, "cloud_pan", run, True),12)
        self.assertEqual(st.duration(st.JAVA, "cloud_tower", run, False),12)
        self.assertEqual(st.duration(st.JAVA, "cloud_ascent", run, True),300)
        self.assertEqual(st.duration(st.JAVA, "cloud_drift", run, True),180)
        self.assertEqual(st.duration(st.JAVA, "cloud_steady", run, False),300)
        self.assertEqual(st.duration(st.JAVA, "cloud_lock", run, False),12)

    def test_reference_uses_matching_world_and_wind(self):
        here = Path.cwd()
        common = dict(scene="cloud_pan", mode="pan", files=[1, 2, 3], sweep=[0,0,0,8,0])
        a = NS(directory=here, run={"world": "run"}, pose={"clock":120.}, **common)
        b = NS(directory=here.parent, run={"world": "alpine"}, pose={"clock":120.}, **common)
        with self.assertRaisesRegex(ValueError, "world"):
            st.verify_reference(a, b)
        b.run = a.run
        st.verify_reference(a, b)
        b.pose["clock"] += 1.
        with self.assertRaisesRegex(ValueError, "camera"):
            st.verify_reference(a, b)

    def test_review_peak(self):
        rows=[dict.fromkeys(st.FLOOR,0.) for _ in range(15)]
        for i,r in enumerate(rows):
            r.update(frame=i+1,tracked_pct=85.)
        rows[7]["jump_peak"]=10.
        events=st.review(rows,[{}]*len(rows),3)
        self.assertEqual(len(events),1)
        self.assertEqual(events[0]["frame"],8)
        self.assertTrue(events[0]["outlier"])


if __name__ == "__main__":
    unittest.main()
